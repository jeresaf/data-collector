package org.odk.platform.service;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/**
 * Inert cryptographic contract for explicit historical mappings. The V1 typed
 * envelope binds only destination fields; this separate domain also binds the
 * explicit source paths, independent endorsement, external consent evidence,
 * and intended mobile actor. No issuer, registry enrollment, answer access,
 * endpoint or transfer capability is introduced.
 */
public final class ExplicitMappingAuthorizationEnvelope {
    private ExplicitMappingAuthorizationEnvelope() { }

    public record Scope(SignedMappingGrantVerifier.Grant identity,
                        ExplicitMappingManifest manifest, UUID intendedActorId,
                        String endorsementSha256, String consentEvidenceSha256,
                        Instant consentExpiresAt) {
        public Scope {
            if (identity == null || manifest == null || intendedActorId == null ||
                    intendedActorId.equals(new UUID(0, 0)) ||
                    intendedActorId.equals(identity.originalReviewerId()) ||
                    intendedActorId.equals(identity.finalSignerId()) ||
                    !hash(endorsementSha256) || !hash(consentEvidenceSha256) ||
                    consentExpiresAt == null || consentExpiresAt.getNano() != 0 ||
                    identity.expiresAt().isAfter(consentExpiresAt) ||
                    !manifest.matchesScope(identity.workId(), identity.sourceSubmissionId(),
                            identity.targetFormVersionId(), identity.sourceXFormSha256(),
                            identity.targetXFormSha256())) {
                throw new IllegalArgumentException("Exact explicit mapping evidence scope required");
            }
            var destinations = manifest.rules().stream().map(rule ->
                    new SignedMappingGrantVerifier.FieldRule(rule.targetPath(),
                            SignedMappingGrantVerifier.NativeType.valueOf(rule.type().name()))).toList();
            if (!identity.fieldRules().equals(destinations)) {
                throw new IllegalArgumentException("Explicit mapping destinations differ from signed scope");
            }
        }
    }

    public record Envelope(Scope scope, String signatureBase64Url) {
        public Envelope {
            if (scope == null || signatureBase64Url == null ||
                    !signatureBase64Url.matches("[A-Za-z0-9_-]{86}")) {
                throw new IllegalArgumentException("Canonical Ed25519 envelope required");
            }
            byte[] bytes = Base64.getUrlDecoder().decode(signatureBase64Url);
            if (bytes.length != 64 || !Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(bytes).equals(signatureBase64Url)) {
                throw new IllegalArgumentException("Canonical Ed25519 envelope required");
            }
        }
    }

    /** Must be independently derived from live server state, never the envelope. */
    public record Expected(SignedMappingGrantVerifier.ExpectedContext identity,
                           ExplicitMappingManifest manifest, UUID intendedActorId,
                           String endorsementSha256, String consentEvidenceSha256,
                           Instant consentExpiresAt) {
        boolean matches(Scope scope) {
            return identity != null && identity.matches(scope.identity()) &&
                    Objects.equals(manifest, scope.manifest()) &&
                    Objects.equals(intendedActorId, scope.intendedActorId()) &&
                    Objects.equals(endorsementSha256, scope.endorsementSha256()) &&
                    Objects.equals(consentEvidenceSha256, scope.consentEvidenceSha256()) &&
                    Objects.equals(consentExpiresAt, scope.consentExpiresAt());
        }
    }

    /** Must consult live server veto, key/grant revocation and consent withdrawal. */
    @FunctionalInterface
    public interface CurrentVeto {
        boolean isBlocked(UUID grantId, String keyId, String consentEvidenceSha256) throws Exception;
    }

    public record Evidence(UUID grantId, String state, boolean canReadHistoricalAnswers,
                           boolean canIssueGrant, boolean canTransfer,
                           boolean canFinalize, boolean canSubmit) {
        public Evidence {
            if (canReadHistoricalAnswers || canIssueGrant || canTransfer || canFinalize || canSubmit) {
                throw new IllegalArgumentException("Signature evidence is not operational authority");
            }
        }
    }

    public static Evidence inspect(Envelope envelope, PublicKey trustedKey, Expected expected,
                                   Instant now, CurrentVeto veto) {
        if (envelope == null || trustedKey == null || expected == null || now == null || veto == null) {
            return result(envelope, "BLOCKED_MISSING_VERIFICATION_CONTEXT");
        }
        Scope scope = envelope.scope();
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(trustedKey);
            verifier.update(canonicalBytes(scope));
            if (!verifier.verify(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()))) {
                return result(envelope, "BLOCKED_BAD_SIGNATURE");
            }
        } catch (GeneralSecurityException | RuntimeException failure) {
            return result(envelope, "BLOCKED_UNTRUSTED_KEY_OR_SIGNATURE");
        }
        if (!expected.matches(scope)) {
            return result(envelope, "BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT");
        }
        if (now.isBefore(scope.identity().notBefore()) || !now.isBefore(scope.identity().expiresAt()) ||
                !now.isBefore(scope.consentExpiresAt())) {
            return result(envelope, "BLOCKED_NOT_YET_VALID_OR_EXPIRED");
        }
        try {
            if (veto.isBlocked(scope.identity().grantId(), scope.identity().signingKeyId(),
                    scope.consentEvidenceSha256())) {
                return result(envelope, "BLOCKED_REVOKED_WITHDRAWN_OR_DENIED");
            }
        } catch (Exception unavailable) {
            return result(envelope, "BLOCKED_VETO_UNAVAILABLE");
        }
        return result(envelope, "VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT");
    }

    /** Length-framed, domain-separated encoding. Cannot verify as the V1 grant. */
    public static byte[] canonicalBytes(Scope scope) {
        Objects.requireNonNull(scope);
        try {
            var output = new ByteArrayOutputStream();
            var data = new DataOutputStream(output);
            write(data, "DATA_COLLECTOR_EXPLICIT_AUTHORIZATION_V1".getBytes(StandardCharsets.US_ASCII));
            write(data, SignedMappingGrantVerifier.canonicalBytes(scope.identity()));
            write(data, scope.manifest().canonicalBytes());
            data.writeLong(scope.intendedActorId().getMostSignificantBits());
            data.writeLong(scope.intendedActorId().getLeastSignificantBits());
            write(data, scope.endorsementSha256().getBytes(StandardCharsets.US_ASCII));
            write(data, scope.consentEvidenceSha256().getBytes(StandardCharsets.US_ASCII));
            data.writeLong(scope.consentExpiresAt().getEpochSecond());
            data.flush();
            return output.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException("Cannot encode explicit authorization scope", impossible);
        }
    }

    private static void write(DataOutputStream data, byte[] bytes) throws IOException {
        data.writeInt(bytes.length);
        data.write(bytes);
    }

    private static Evidence result(Envelope envelope, String state) {
        return new Evidence(envelope == null ? null : envelope.scope().identity().grantId(),
                state, false, false, false, false, false);
    }

    private static boolean hash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
