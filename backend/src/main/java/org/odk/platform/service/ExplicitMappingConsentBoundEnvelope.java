package org.odk.platform.service;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;

/**
 * Separate V2 signature domain binding independently verified consent.
 * Inert evidence contract: no issuer, trusted verifier, endpoint or authority.
 * A V1 signature cannot be promoted to a V2 signature.
 */
public final class ExplicitMappingConsentBoundEnvelope {
    private ExplicitMappingConsentBoundEnvelope() { }

    public record ConsentBinding(String subjectReferenceSha256, String verificationEvidenceSha256,
                                 String verifierReference, Instant verifiedAt, Instant expiresAt) {
        public ConsentBinding {
            if (!hash(subjectReferenceSha256) || !hash(verificationEvidenceSha256) ||
                    verifierReference == null || !verifierReference.matches("[A-Za-z0-9_.:-]{1,128}") ||
                    verifiedAt == null || expiresAt == null || verifiedAt.getNano()!=0 ||
                    expiresAt.getNano()!=0 || !expiresAt.isAfter(verifiedAt))
                throw new IllegalArgumentException("Exact independent consent binding required");
        }
    }

    public record Scope(ExplicitMappingAuthorizationEnvelope.Scope mapping, ConsentBinding consent) {
        public Scope {
            Objects.requireNonNull(mapping);
            Objects.requireNonNull(consent);
            if (consent.verificationEvidenceSha256().equals(mapping.consentEvidenceSha256()) ||
                    consent.verifiedAt().isAfter(mapping.identity().issuedAt()) ||
                    consent.expiresAt().isAfter(mapping.consentExpiresAt()) ||
                    mapping.identity().expiresAt().isAfter(consent.expiresAt()))
                throw new IllegalArgumentException("Independent consent validity must cover signed mapping");
        }
    }

    public record Envelope(Scope scope, String signatureBase64Url) {
        public Envelope {
            Objects.requireNonNull(scope);
            if (signatureBase64Url == null || !signatureBase64Url.matches("[A-Za-z0-9_-]{86}"))
                throw new IllegalArgumentException("Canonical Ed25519 signature required");
            byte[] signature = Base64.getUrlDecoder().decode(signatureBase64Url);
            if (signature.length!=64 || !Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(signature).equals(signatureBase64Url))
                throw new IllegalArgumentException("Canonical Ed25519 signature required");
        }
    }

    public static byte[] canonicalBytes(Scope scope) {
        Objects.requireNonNull(scope);
        try {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            write(out, "DATA_COLLECTOR_EXPLICIT_CONSENT_BOUND_V2".getBytes(StandardCharsets.US_ASCII));
            write(out, ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope.mapping()));
            write(out, scope.consent().subjectReferenceSha256().getBytes(StandardCharsets.US_ASCII));
            write(out, scope.consent().verificationEvidenceSha256().getBytes(StandardCharsets.US_ASCII));
            write(out, scope.consent().verifierReference().getBytes(StandardCharsets.US_ASCII));
            out.writeLong(scope.consent().verifiedAt().getEpochSecond());
            out.writeLong(scope.consent().expiresAt().getEpochSecond());
            out.flush();
            return bytes.toByteArray();
        } catch (IOException impossible) {
            throw new IllegalStateException("Cannot encode consent-bound evidence", impossible);
        }
    }

    /** Expected scope must be independently derived, never copied from the request. */
    public static boolean matchesSignatureEvidence(Envelope envelope, Scope expected,
                                                   PublicKey trustedKey, Instant now) {
        if (envelope == null || expected == null || trustedKey == null || now == null ||
                !expected.equals(envelope.scope()) ||
                now.isBefore(expected.mapping().identity().notBefore()) ||
                !now.isBefore(expected.mapping().identity().expiresAt()) ||
                now.isBefore(expected.consent().verifiedAt()) ||
                !now.isBefore(expected.consent().expiresAt())) return false;
        try {
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(trustedKey);
            verifier.update(canonicalBytes(expected));
            return verifier.verify(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()));
        } catch (Exception rejected) {
            return false;
        }
    }

    private static void write(DataOutputStream out, byte[] bytes) throws IOException {
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    private static boolean hash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
