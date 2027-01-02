package org.odk.platform.service;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/** Evidence-only independent custody attestation. The verifier key and policy
 * pin must be supplied by an independently approved server-side trust source,
 * never by the enrollment operator or a request body. */
public final class ExplicitMappingCustodyAttestation {
    private ExplicitMappingCustodyAttestation() {}
    private static final byte[] SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");

    public record Scope(ExplicitMappingCustodyPreflight.Ceremony ceremony,
                        String nonce, String challengeSha256, String possessionSignatureSha256) {
        public Scope {
            if (ceremony == null || !hash(nonce) || !hash(challengeSha256) || !hash(possessionSignatureSha256))
                throw new IllegalArgumentException("Exact possession scope required");
        }
    }

    public record Statement(Scope scope, String providerReference, String policySha256,
                            String verificationEvidenceSha256, String verifierKeySha256,
                            long verifiedAt, long expiresAt) {
        public Statement {
            if (scope == null || providerReference == null || !providerReference.matches("[A-Za-z0-9_.:-]{1,128}") ||
                    !hash(policySha256) || !hash(verificationEvidenceSha256) || !hash(verifierKeySha256) ||
                    verifiedAt <= 0 || expiresAt <= verifiedAt || expiresAt - verifiedAt > 86400 ||
                    verificationEvidenceSha256.equals(scope.ceremony().externalBundleSha256()))
                throw new IllegalArgumentException("Exact independent custody evidence required");
        }
    }

    /** Signed domain represents a positive independent finding of non-exportable
     * custody, approved provider and policy, not merely possession. */
    public static byte[] canonicalBytes(Statement statement) {
        try {
            var bytes = new ByteArrayOutputStream();
            var scope = statement.scope();
            var c = scope.ceremony();
            try (var out = new DataOutputStream(bytes)) {
                for (String field : new String[]{"DC_CUSTODY_NONEXPORTABLE_ATTESTATION_V1",
                        c.projectId().toString(), c.requestId().toString(), c.keyId(), c.keySha256(),
                        c.ceremonySha256(), c.externalBundleSha256(), scope.nonce(),
                        scope.challengeSha256(), scope.possessionSignatureSha256(),
                        statement.providerReference(), statement.policySha256(),
                        statement.verificationEvidenceSha256(), statement.verifierKeySha256(),
                        Long.toString(statement.verifiedAt()), Long.toString(statement.expiresAt())}) {
                    byte[] b = field.getBytes(StandardCharsets.US_ASCII);
                    out.writeInt(b.length); out.write(b);
                }
            }
            return bytes.toByteArray();
        } catch (Exception rejected) {
            throw new IllegalArgumentException("Invalid custody attestation");
        }
    }

    public record Evidence(boolean verifiedAttestationSignature) {
        public boolean trustedKeyRegistered() { return false; }
        public boolean canIssueGrant() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canSubmit() { return false; }
    }

    public static Evidence verify(Scope expected, Statement statement, String signature,
                                  byte[] verifierSpki, String expectedVerifierPin,
                                  String expectedProvider, String expectedPolicy, Instant now,
                                  long possessionVerifiedAt) {
        try {
            if (expected == null || statement == null || !expected.equals(statement.scope()) ||
                    now == null || possessionVerifiedAt <= 0 || statement.verifiedAt() < possessionVerifiedAt ||
                    now.getEpochSecond() < statement.verifiedAt() || now.getEpochSecond() >= statement.expiresAt() ||
                    !hash(expectedVerifierPin) || expectedVerifierPin.equals(expected.ceremony().keySha256()) ||
                    !expectedVerifierPin.equals(statement.verifierKeySha256()) ||
                    !statement.providerReference().equals(expectedProvider) ||
                    !statement.policySha256().equals(expectedPolicy) ||
                    verifierSpki == null || verifierSpki.length != 44 ||
                    signature == null || !signature.matches("[A-Za-z0-9_-]{86}")) return new Evidence(false);
            byte[] spki = verifierSpki.clone();
            if (!Arrays.equals(SPKI_PREFIX, Arrays.copyOf(spki, SPKI_PREFIX.length)) ||
                    !expectedVerifierPin.equals(digest(spki))) return new Evidence(false);
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
            if (!Arrays.equals(spki, key.getEncoded())) return new Evidence(false);
            byte[] sig = Base64.getUrlDecoder().decode(signature);
            if (sig.length != 64 || !Base64.getUrlEncoder().withoutPadding().encodeToString(sig).equals(signature))
                return new Evidence(false);
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(canonicalBytes(statement));
            return new Evidence(verifier.verify(sig));
        } catch (Exception rejected) {
            return new Evidence(false);
        }
    }

    static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception e) { throw new IllegalStateException("SHA-256 unavailable"); }
    }
    private static boolean hash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
}
