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

/**
 * Internal evidence-only registration. No HTTP route or production custody
 * adapter is installed. Registration is not permission to retrieve answers.
 * Live use-stage authorization remains mandatory.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingEvidenceRegistrationService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingAuthorizationContextService contexts;
    private final ExplicitMappingTrustKeyResolver keys;

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ExplicitMappingAuthorizationEnvelope.Envelope register(
            UUID project, UUID work, UUID recommendation, String authorization,
            ExplicitMappingConsentEvidenceService.Scope scope, String keyId,
            Duration lifetime, ExplicitMappingEvidenceSigner.Custody custody)
            throws GeneralSecurityException {
        // Existing work lock also serializes consent withdrawal and final denial.
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        var candidate = contexts.inspect(project, work, recommendation, authorization, scope);
        Integer existing = jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_explicit_grant_registry
                WHERE recommendation_id = ?
                """, Integer.class, recommendation);
        if (existing == null || existing != 0) {
            throw new IllegalStateException("Evidence already registered or registry unavailable");
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        var key = keys.resolve(project, keyId, now).orElseThrow(
                () -> new IllegalStateException("Trusted signing key unavailable"));
        var envelope = ExplicitMappingEvidenceSigner.signEvidence(candidate, key, now, lifetime, custody);
        // Re-read current context and key after signing. This is evidence only:
        // it cannot establish atomic operational authorization against all races.
        // Do not hold the key lock during external custody; serialize the final
        // registration with revocation and re-read the key after acquiring it.
        ExplicitMappingTrustKeyResolver.lockForEvidenceWrite(jdbc, project, keyId);
        Instant after = Instant.now();
        var current = contexts.inspect(project, work, recommendation, authorization, scope);
        var currentKey = keys.resolve(project, keyId, after).orElseThrow(
                () -> new IllegalStateException("Trusted signing key changed"));
        if (!candidate.equals(current) ||
                !Arrays.equals(key.publicKey().getEncoded(), currentKey.publicKey().getEncoded()) ||
                !key.validFrom().equals(currentKey.validFrom()) ||
                !key.validUntil().equals(currentKey.validUntil()) ||
                !after.isBefore(envelope.scope().identity().expiresAt())) {
            throw new IllegalStateException("Evidence context changed during signing");
        }
        int inserted = jdbc.update("""
                INSERT INTO typed_mapping_explicit_grant_registry
                (grant_id, recommendation_id, signing_key_id,
                 canonical_envelope_sha256, signature_sha256)
                VALUES (?, ?, ?, ?, ?)
                """, envelope.scope().identity().grantId(), recommendation, keyId,
                hash(ExplicitMappingAuthorizationEnvelope.canonicalBytes(envelope.scope())),
                hash(Base64.getUrlDecoder().decode(envelope.signatureBase64Url())));
        if (inserted != 1) throw new IllegalStateException("Evidence registration failed");
        if (!Instant.now().isBefore(envelope.scope().identity().expiresAt()))
            throw new IllegalStateException("Evidence expired during registration");
        return envelope;
    }

    private static String hash(byte[] bytes) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
