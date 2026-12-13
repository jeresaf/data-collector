package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Internal verification of explicitly registered signed mapping evidence.
 * This registry has no issuer, key-enrollment path, endpoint, answer access
 * or operational authority. A successful result is advisory only.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingAuthorizationRegistry {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingAuthorizationContextService contexts;

    private record Registered(String keyId, String canonicalHash, String signatureHash,
                              byte[] publicKey, Instant validFrom, Instant validUntil) { }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExplicitMappingAuthorizationEnvelope.Evidence inspect(
            UUID project, UUID work, UUID recommendation, String authorization,
            ExplicitMappingConsentEvidenceService.Scope requested,
            ExplicitMappingAuthorizationEnvelope.Envelope envelope) {
        UUID id = envelope == null ? null : envelope.scope().identity().grantId();
        if (envelope == null || requested == null) return blocked(id, "BLOCKED_MISSING_EXPLICIT_CONTEXT");
        try {
            // Independently rederive current source, actor, reviewer, native
            // schema, endorsement and consent evidence under the web principal.
            var current = contexts.inspect(project, work, recommendation, authorization, requested);
            var identity = envelope.scope().identity();
            var rows = jdbc.query("""
                    SELECT registry.signing_key_id, registry.canonical_envelope_sha256,
                           registry.signature_sha256, trusted.public_key_spki,
                           trusted.valid_from, trusted.valid_until
                    FROM typed_mapping_explicit_grant_registry registry
                    JOIN typed_mapping_trust_keys trusted ON trusted.key_id = registry.signing_key_id
                    WHERE registry.grant_id = ? AND registry.recommendation_id = ?
                      AND trusted.project_id = ? AND trusted.algorithm = 'Ed25519'
                    """, (rs, n) -> new Registered(rs.getString(1), rs.getString(2),
                    rs.getString(3), rs.getBytes(4), rs.getTimestamp(5).toInstant(),
                    rs.getTimestamp(6).toInstant()), id, recommendation, project);
            if (rows.size() != 1) return blocked(id, "BLOCKED_UNREGISTERED_EXPLICIT_ENVELOPE");
            var row = rows.get(0);
            Instant now = Instant.now();
            if (row.publicKey() == null || row.publicKey().length < 32 ||
                    row.publicKey().length > 128 || now.isBefore(row.validFrom()) ||
                    !now.isBefore(row.validUntil()) || identity.issuedAt().isBefore(row.validFrom()) ||
                    identity.expiresAt().isAfter(row.validUntil())) {
                return blocked(id, "BLOCKED_KEY_NOT_TRUSTED_AT_TIME");
            }
            if (!hash(ExplicitMappingAuthorizationEnvelope.canonicalBytes(envelope.scope()))
                    .equals(row.canonicalHash()) ||
                    !hash(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()))
                    .equals(row.signatureHash())) {
                return blocked(id, "BLOCKED_EXPLICIT_REGISTRY_DRIFT");
            }
            var fields = current.manifest().rules().stream().map(rule ->
                    new SignedMappingGrantVerifier.FieldRule(rule.targetPath(),
                            SignedMappingGrantVerifier.NativeType.valueOf(rule.type().name()))).toList();
            var expectedIdentity = new SignedMappingGrantVerifier.ExpectedContext(
                    current.projectId(), current.workId(), current.recommendationId(),
                    current.sourceSubmissionId(), current.targetFormVersionId(),
                    current.originalReviewerId(), current.independentSignerId(),
                    current.sourceInstanceId(), current.sourceXmlSha256(),
                    current.manifest().sourceXFormSha256(), current.manifest().targetXFormSha256(),
                    current.recommendationSha256(), row.keyId(), fields);
            var expected = new ExplicitMappingAuthorizationEnvelope.Expected(expectedIdentity,
                    current.manifest(), current.intendedActorId(), current.endorsementSha256(),
                    current.consentEvidenceSha256(), current.consentExpiresAt());
            var key = KeyFactory.getInstance("Ed25519").generatePublic(
                    new X509EncodedKeySpec(row.publicKey()));
            return ExplicitMappingAuthorizationEnvelope.inspect(envelope, key, expected, now,
                    (grantId, keyId, consentDigest) -> {
                        Integer count = jdbc.queryForObject("""
                                SELECT
                                  (SELECT COUNT(*) FROM typed_mapping_explicit_grant_revocations WHERE grant_id = ?) +
                                  (SELECT COUNT(*) FROM typed_mapping_key_revocations WHERE key_id = ?) +
                                  (SELECT COUNT(*) FROM typed_mapping_final_denials WHERE recommendation_id = ?) +
                                  (SELECT COUNT(*) FROM typed_mapping_consent_withdrawals WHERE recommendation_id = ?)
                                """, Integer.class, grantId, keyId, recommendation, recommendation);
                        return count == null || count != 0;
                    });
        } catch (Exception failure) {
            // Database, authentication, live-evidence and cryptographic errors
            // cannot produce a positive result. No private diagnostics escape.
            return blocked(id, "BLOCKED_EXPLICIT_CONTEXT_OR_REGISTRY_UNAVAILABLE");
        }
    }

    private static String hash(byte[] value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
    }

    private static ExplicitMappingAuthorizationEnvelope.Evidence blocked(UUID id, String state) {
        return new ExplicitMappingAuthorizationEnvelope.Evidence(id, state,
                false, false, false, false, false);
    }
}
