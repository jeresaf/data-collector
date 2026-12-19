package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/** Internal V2 evidence registration only. No operational authority or HTTP endpoint. */
@Service
@RequiredArgsConstructor
public class ExplicitMappingConsentBoundRegistrationService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingAuthorizationContextService contexts;
    private final ExplicitMappingTrustKeyResolver keys;

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ExplicitMappingConsentBoundEnvelope.Envelope register(
            UUID project, UUID work, UUID recommendation, String authorization,
            ExplicitMappingConsentEvidenceService.Scope requested, String keyId,
            Duration lifetime, ExplicitMappingEvidenceSigner.Custody custody)
            throws GeneralSecurityException {
        if (custody == null) throw new IllegalArgumentException("Custody required");
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        var candidate = contexts.inspect(project, work, recommendation, authorization, requested);
        var binding = binding(candidate, Instant.now());
        Integer prior = jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_consent_bound_registry WHERE recommendation_id=?
                """, Integer.class, recommendation);
        if (prior == null || prior != 0) throw new IllegalStateException("V2 already registered");
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var key = keys.resolve(project, keyId, now).orElseThrow();
        var scope = new ExplicitMappingConsentBoundEnvelope.Scope(
                ExplicitMappingEvidenceSigner.deriveScope(candidate, key, now, lifetime), binding);
        byte[] canonical = ExplicitMappingConsentBoundEnvelope.canonicalBytes(scope);
        byte[] raw = custody.sign(project, keyId, canonical.clone());
        if (raw == null || raw.length != 64) throw new GeneralSecurityException("Invalid custody signature");
        var envelope = new ExplicitMappingConsentBoundEnvelope.Envelope(scope,
                Base64.getUrlEncoder().withoutPadding().encodeToString(raw));
        // Do not hold the key lock during external custody; serialize the final
        // registration with revocation and re-read the key after acquiring it.
        ExplicitMappingTrustKeyResolver.lockForEvidenceWrite(jdbc, project, keyId);
        Instant after = Instant.now();
        var current = contexts.inspect(project, work, recommendation, authorization, requested);
        var currentBinding = binding(current, after);
        var currentKey = keys.resolve(project, keyId, after).orElseThrow();
        if (!candidate.equals(current) || !binding.equals(currentBinding) ||
                !Arrays.equals(key.publicKey().getEncoded(), currentKey.publicKey().getEncoded()) ||
                !key.validFrom().equals(currentKey.validFrom()) ||
                !key.validUntil().equals(currentKey.validUntil()) ||
                !ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(envelope,
                        scope, currentKey.publicKey(), after))
            throw new GeneralSecurityException("V2 signing context changed or signature invalid");
        int inserted = jdbc.update("""
                INSERT INTO typed_mapping_consent_bound_registry
                (grant_id, recommendation_id, project_id, work_item_id, intended_actor_id,
                 signing_key_id, verification_evidence_sha256, canonical_envelope_sha256, signature_sha256)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, scope.mapping().identity().grantId(), recommendation, project, work,
                candidate.intendedActorId(), keyId, binding.verificationEvidenceSha256(),
                hash(canonical), hash(raw));
        if (inserted != 1) throw new IllegalStateException("V2 registration failed");
        if (!Instant.now().isBefore(scope.mapping().identity().expiresAt()) ||
                !Instant.now().isBefore(binding.expiresAt()))
            throw new IllegalStateException("Evidence expired during registration");
        return envelope;
    }

    private ExplicitMappingConsentBoundEnvelope.ConsentBinding binding(
            ExplicitMappingAuthorizationContextService.Candidate c, Instant now) {
        var rows = jdbc.query("""
                SELECT v.subject_reference_sha256, v.verification_evidence_sha256,
                       v.verifier_reference, v.verified_epoch_second, v.expires_epoch_second
                FROM typed_mapping_verified_consent v
                WHERE v.recommendation_id=? AND v.project_id=? AND v.work_item_id=?
                  AND v.source_submission_id=? AND v.target_form_version_id=? AND v.intended_actor_id=?
                  AND v.manifest_sha256=? AND v.attestation_sha256=?
                  AND v.verified_epoch_second<=? AND v.expires_epoch_second>?
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_verified_consent_withdrawals x
                      WHERE x.recommendation_id=v.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_withdrawals x
                      WHERE x.recommendation_id=v.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_consumptions x
                      WHERE x.recommendation_id=v.recommendation_id)
                """, (rs,n) -> new ExplicitMappingConsentBoundEnvelope.ConsentBinding(
                    rs.getString(1), rs.getString(2), rs.getString(3),
                    Instant.ofEpochSecond(rs.getLong(4)), Instant.ofEpochSecond(rs.getLong(5))),
                c.recommendationId(), c.projectId(), c.workId(), c.sourceSubmissionId(),
                c.targetFormVersionId(), c.intendedActorId(), c.manifest().sha256(),
                c.consentEvidenceSha256(), now.getEpochSecond(), now.getEpochSecond());
        if (rows.size()!=1) throw new IllegalStateException("Current independent consent required");
        return rows.get(0);
    }

    private static String hash(byte[] bytes) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
