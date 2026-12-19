package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import java.sql.Timestamp;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Internal evidence-only consumption rehearsal. Not an operational grant
 * consumer: no mobile authentication adapter or delivery endpoint is installed.
 * A production consumer must separately establish mobile identity, trusted
 * verifier custody and a transactionally consistent authorization decision.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingConsumptionService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingAuthorizationContextService contexts;
    private final ExplicitMappingAuthorizationRegistry registry;
    private final ExplicitMappingVerifiedConsentLedger consent;

    public record Receipt(UUID receiptId, UUID grantId, UUID recommendationId, UUID requestId) {
        public boolean canReadHistoricalAnswers() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canSubmit() { return false; }
        public boolean canIssueGrant() { return false; }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Receipt recordEvidenceConsumption(UUID project, UUID work, UUID recommendation,
            String authorization, ExplicitMappingConsentEvidenceService.Scope requested,
            ExplicitMappingAuthorizationEnvelope.Envelope envelope, UUID requestId) throws Exception {
        if (envelope == null || requestId == null || requestId.equals(new UUID(0, 0)))
            throw new IllegalArgumentException("Exact envelope and request identity required");

        // Reuse the lock shared by evidence registration and withdrawal.
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        var current = contexts.inspect(project, work, recommendation, authorization, requested);
        var identity = envelope.scope().identity();
        UUID grant = identity.grantId();
        if (!project.equals(identity.projectId()) || !work.equals(identity.workId()) ||
                !recommendation.equals(identity.recommendationId()) ||
                !current.intendedActorId().equals(envelope.scope().intendedActorId()))
            throw new IllegalStateException("Consumption scope differs");

        Integer previous = jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_explicit_consumptions
                WHERE grant_id=? OR recommendation_id=? OR request_id=?
                """, Integer.class, grant, recommendation, requestId);
        if (previous == null || previous != 0)
            throw new IllegalStateException("Consumption already recorded");

        ExplicitMappingTrustKeyResolver.lockForEvidenceWrite(jdbc, project, identity.signingKeyId());
        // Evidence only. Work and key locks serialize known veto writers,
        // but not every administrative mutation.
        var evidence = registry.inspect(project, work, recommendation, authorization, requested, envelope);
        if (!"VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT".equals(evidence.state()) ||
                !consent.hasCurrentEvidence(project, work, recommendation, authorization, requested))
            throw new IllegalStateException("Current evidence unavailable");

        String canonical = hash(ExplicitMappingAuthorizationEnvelope.canonicalBytes(envelope.scope()));
        String signature = hash(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()));
        UUID receipt = UUID.randomUUID();
        Instant now = Instant.now();
        if (!now.isBefore(identity.expiresAt()) || !now.isBefore(current.consentExpiresAt()))
            throw new IllegalStateException("Evidence expired");

        // Conditional insert rechecks persisted scope, expiry and known vetoes.
        // It does not establish atomic operational authorization against all
        // concurrent revocations. The unique constraints are the replay barrier.
        ExplicitMappingConsumptionClaim.reserve(jdbc, requestId, recommendation, grant, receipt,
                ExplicitMappingConsumptionClaim.Protocol.V1);
        now = Instant.now();
        if (!now.isBefore(identity.expiresAt()) || !now.isBefore(current.consentExpiresAt()))
            throw new IllegalStateException("Evidence expired during reservation");
        int inserted = jdbc.update("""
                INSERT INTO typed_mapping_explicit_consumptions
                (grant_id, recommendation_id, project_id, work_item_id, intended_actor_id,
                 canonical_envelope_sha256, signature_sha256, verification_evidence_sha256,
                 request_id, receipt_id)
                SELECT r.grant_id, c.recommendation_id, c.project_id, c.work_item_id,
                       c.intended_actor_id, r.canonical_envelope_sha256, r.signature_sha256,
                       c.verification_evidence_sha256, ?, ?
                FROM typed_mapping_explicit_grant_registry r
                JOIN typed_mapping_verified_consent c ON c.recommendation_id=r.recommendation_id
                JOIN typed_mapping_trust_keys k ON k.key_id=r.signing_key_id
                WHERE r.grant_id=? AND c.recommendation_id=? AND c.project_id=?
                  AND c.work_item_id=? AND c.intended_actor_id=?
                  AND r.canonical_envelope_sha256=? AND r.signature_sha256=?
                  AND c.manifest_sha256=? AND c.attestation_sha256=?
                  AND c.verified_epoch_second<=? AND c.expires_epoch_second>? AND k.project_id=c.project_id
                  AND r.signing_key_id=? AND k.algorithm='Ed25519'
                  AND k.valid_from<=? AND k.valid_until>?
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_key_revocations v WHERE v.key_id=k.key_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_grant_revocations v WHERE v.grant_id=r.grant_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_final_denials v WHERE v.recommendation_id=c.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_withdrawals v WHERE v.recommendation_id=c.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_verified_consent_withdrawals v WHERE v.recommendation_id=c.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_bound_consumptions v WHERE v.recommendation_id=c.recommendation_id OR v.request_id=?)
                """, requestId, receipt, grant, recommendation, project, work, current.intendedActorId(),
                canonical, signature, current.manifest().sha256(), current.consentEvidenceSha256(),
                now.getEpochSecond(), now.getEpochSecond(), identity.signingKeyId(),
                Timestamp.from(now), Timestamp.from(now), requestId);
        if (inserted != 1) throw new IllegalStateException("Evidence consumption blocked");
        Instant after = Instant.now();
        if (!after.isBefore(identity.expiresAt()) || !after.isBefore(current.consentExpiresAt()))
            throw new IllegalStateException("Evidence expired during consumption");
        return new Receipt(receipt, grant, recommendation, requestId);
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
