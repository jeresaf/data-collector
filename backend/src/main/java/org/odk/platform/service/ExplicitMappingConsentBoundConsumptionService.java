package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import java.time.Instant;
import java.sql.Timestamp;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Mobile-authenticated single-use evidence rehearsal. No answer extraction,
 * endpoint or production authority. Work and key locks are a foundation,
 * not proof of serialization against every administrative mutation.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingConsentBoundConsumptionService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingMobileSignatureEvidenceService verifier;
    private final ExplicitMappingMobileScopeService mobile;

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ExplicitMappingConsumptionService.Receipt record(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope, UUID requestId) {
        if (envelope == null || requestId == null || requestId.equals(new UUID(0, 0)))
            throw new IllegalArgumentException("Exact V2 envelope and request required");
        var scope = envelope.scope().mapping();
        var identity = scope.identity();
        mobile.inspect(project, work, scope);
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        var keyLocks = jdbc.query("""
                SELECT key_id FROM typed_mapping_trust_keys
                WHERE project_id=? AND key_id=? FOR UPDATE
                """, (rs,n) -> rs.getString(1), project, identity.signingKeyId());
        if (keyLocks.size()!=1) throw new IllegalStateException("Current key unavailable");
        var proof = verifier.inspectV2(project, work, envelope);
        if (!"MOBILE_REGISTERED_V2_EVIDENCE_ONLY_NO_AUTHORITY".equals(proof.state()))
            throw new IllegalStateException("Current V2 evidence unavailable");
        var binding = envelope.scope().consent();
        String canonical = hash(ExplicitMappingConsentBoundEnvelope.canonicalBytes(envelope.scope()));
        String signature = hash(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()));
        requireCurrent(envelope, Instant.now());
        UUID receipt = UUID.randomUUID();
        ExplicitMappingConsumptionClaim.reserve(jdbc, requestId, identity.recommendationId(),
                identity.grantId(), receipt, ExplicitMappingConsumptionClaim.Protocol.V2);
        // Reservation may wait on a competing transaction. Use fresh wall-clock
        // time, not PostgreSQL's transaction-start CURRENT_TIMESTAMP.
        Instant now = Instant.now();
        requireCurrent(envelope, now);
        int inserted = jdbc.update("""
                INSERT INTO typed_mapping_consent_bound_consumptions
                (grant_id, recommendation_id, request_id, receipt_id)
                SELECT r.grant_id, r.recommendation_id, ?, ?
                FROM typed_mapping_consent_bound_registry r
                JOIN typed_mapping_verified_consent c ON c.recommendation_id=r.recommendation_id
                JOIN typed_mapping_trust_keys k ON k.key_id=r.signing_key_id
                WHERE r.grant_id=? AND r.recommendation_id=? AND r.project_id=?
                  AND r.work_item_id=? AND r.intended_actor_id=?
                  AND r.signing_key_id=? AND r.canonical_envelope_sha256=? AND r.signature_sha256=?
                  AND r.verification_evidence_sha256=c.verification_evidence_sha256
                  AND c.project_id=r.project_id AND c.work_item_id=r.work_item_id
                  AND c.intended_actor_id=r.intended_actor_id
                  AND c.source_submission_id=? AND c.target_form_version_id=?
                  AND c.manifest_sha256=? AND c.attestation_sha256=?
                  AND c.subject_reference_sha256=? AND c.verification_evidence_sha256=?
                  AND c.verifier_reference=? AND c.verified_epoch_second=? AND c.expires_epoch_second=?
                  AND c.verified_epoch_second<=? AND c.expires_epoch_second>?
                  AND k.project_id=r.project_id AND k.algorithm='Ed25519'
                  AND k.valid_from<=? AND k.valid_until>?
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_key_revocations x WHERE x.key_id=k.key_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_final_denials x WHERE x.recommendation_id=r.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_verified_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_consumptions x
                      WHERE x.recommendation_id=r.recommendation_id OR x.request_id=?)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_bound_consumptions x
                      WHERE x.recommendation_id=r.recommendation_id OR x.request_id=?)
                """, requestId, receipt, identity.grantId(), identity.recommendationId(), project,
                work, scope.intendedActorId(), identity.signingKeyId(), canonical, signature,
                identity.sourceSubmissionId(), identity.targetFormVersionId(), scope.manifest().sha256(),
                scope.consentEvidenceSha256(), binding.subjectReferenceSha256(),
                binding.verificationEvidenceSha256(), binding.verifierReference(),
                binding.verifiedAt().getEpochSecond(), binding.expiresAt().getEpochSecond(),
                now.getEpochSecond(), now.getEpochSecond(), Timestamp.from(now), Timestamp.from(now),
                requestId, requestId);
        if (inserted!=1) throw new IllegalStateException("V2 evidence consumption blocked");
        // An expiry during the write must roll back both receipt and replay claim.
        requireCurrent(envelope, Instant.now());
        return new ExplicitMappingConsumptionService.Receipt(receipt, identity.grantId(),
                identity.recommendationId(), requestId);
    }

    private static void requireCurrent(ExplicitMappingConsentBoundEnvelope.Envelope envelope, Instant now) {
        var scope = envelope.scope();
        var identity = scope.mapping().identity();
        if (now.isBefore(identity.notBefore()) || !now.isBefore(identity.expiresAt()) ||
                !now.isBefore(scope.mapping().consentExpiresAt()) ||
                now.isBefore(scope.consent().verifiedAt()) || !now.isBefore(scope.consent().expiresAt()))
            throw new IllegalStateException("V2 evidence outside validity window");
    }

    private static String hash(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }
}
