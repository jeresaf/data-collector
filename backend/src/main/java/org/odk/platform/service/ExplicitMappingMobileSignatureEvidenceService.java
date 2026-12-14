package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.security.MessageDigest;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Read-only mobile registry integrity check. This deliberately does not
 * reconstruct native schema/reviewer policy or grant operational authority.
 * Never use a positive result as an authorization or consumption decision.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingMobileSignatureEvidenceService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingMobileScopeService mobile;
    private final ExplicitMappingTrustKeyResolver keys;

    public record Evidence(UUID grantId, String state) {
        public boolean canReadHistoricalAnswers() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canSubmit() { return false; }
        public boolean canConsume() { return false; }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Evidence inspect(UUID project, UUID work, ExplicitMappingAuthorizationEnvelope.Envelope envelope) {
        if (envelope == null) return new Evidence(null, "BLOCKED_MISSING_ENVELOPE");
        var scope = envelope.scope();
        var identity = scope.identity();
        mobile.inspect(project, work, scope);
        UUID grant = identity.grantId();
        Instant now = Instant.now();
        var key = keys.resolve(project, identity.signingKeyId(), now);
        if (key.isEmpty() || identity.issuedAt().isBefore(key.get().validFrom()) ||
                identity.expiresAt().isAfter(key.get().validUntil()) ||
                now.isBefore(identity.notBefore()) || !now.isBefore(identity.expiresAt()) ||
                !now.isBefore(scope.consentExpiresAt())) return blocked(grant);
        try {
            byte[] canonical = ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope);
            byte[] signature = Base64.getUrlDecoder().decode(envelope.signatureBase64Url());
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key.get().publicKey());
            verifier.update(canonical);
            if (!verifier.verify(signature)) return blocked(grant);
            Integer matches = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM typed_mapping_explicit_grant_registry r
                    JOIN typed_mapping_explicit_endorsements e ON e.recommendation_id=r.recommendation_id
                    JOIN typed_mapping_consent_evidence c ON c.recommendation_id=r.recommendation_id
                    JOIN typed_mapping_verified_consent v ON v.recommendation_id=r.recommendation_id
                    WHERE r.grant_id=? AND r.recommendation_id=? AND r.signing_key_id=?
                      AND r.canonical_envelope_sha256=? AND r.signature_sha256=?
                      AND e.reviewer_id=? AND e.signer_id=? AND e.recommendation_sha256=?
                      AND e.manifest_sha256=? AND e.evidence_sha256=?
                      AND c.endorsement_sha256=e.evidence_sha256 AND c.manifest_sha256=e.manifest_sha256
                      AND c.attestor_id=e.signer_id AND c.evidence_sha256=? AND c.expires_epoch_second=?
                      AND v.project_id=? AND v.work_item_id=? AND v.intended_actor_id=?
                      AND v.source_submission_id=? AND v.target_form_version_id=?
                      AND v.manifest_sha256=e.manifest_sha256 AND v.attestation_sha256=c.evidence_sha256
                      AND v.verified_epoch_second<=? AND v.expires_epoch_second>?
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_grant_revocations x WHERE x.grant_id=r.grant_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_key_revocations x WHERE x.key_id=r.signing_key_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_final_denials x WHERE x.recommendation_id=r.recommendation_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_verified_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_consumptions x WHERE x.grant_id=r.grant_id)
                    """, Integer.class, grant, identity.recommendationId(), identity.signingKeyId(),
                    hash(canonical), hash(signature), identity.originalReviewerId(), identity.finalSignerId(),
                    identity.recommendationEvidenceSha256(), scope.manifest().sha256(), scope.endorsementSha256(),
                    scope.consentEvidenceSha256(), scope.consentExpiresAt().getEpochSecond(),
                    project, work, scope.intendedActorId(), identity.sourceSubmissionId(),
                    identity.targetFormVersionId(), now.getEpochSecond(), now.getEpochSecond());
            if (matches == null || matches != 1) return blocked(grant);
            return new Evidence(grant, "MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY");
        } catch (Exception failure) {
            return blocked(grant);
        }
    }

    private static Evidence blocked(UUID grant) {
        return new Evidence(grant, "BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY");
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
