package org.odk.platform.service;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Offline custody proof-of-possession preflight. The independently verified
 * ceremony packet is an input, NOT established by this cryptographic check.
 * No database trust activation, remote endpoint, private key or grant issuer.
 */
public final class ExplicitMappingCustodyPreflight {
    private ExplicitMappingCustodyPreflight() {}
    private static final byte[] SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Ceremony(UUID projectId, UUID requestId, String keyId,
                           String keySha256, String ceremonySha256, String externalBundleSha256) {
        public Ceremony {
            if (!nonNil(projectId) || !nonNil(requestId) || keyId == null ||
                    !keyId.matches("[A-Za-z0-9_.:-]{1,64}") ||
                    !hash(keySha256) || !hash(ceremonySha256) || !hash(externalBundleSha256))
                throw new IllegalArgumentException("Invalid expected ceremony");
        }
    }

    public record Challenge(Ceremony ceremony, String nonce, long issuedAt, long expiresAt) {
        public Challenge {
            Objects.requireNonNull(ceremony);
            if (!hash(nonce) || issuedAt <= 0 || expiresAt <= issuedAt ||
                    expiresAt - issuedAt > 300)
                throw new IllegalArgumentException("Invalid custody challenge");
        }
    }

    public record Evidence(boolean proofOfPossession) {
        public boolean independentlyAttested() { return false; }
        public boolean trustedKeyRegistered() { return false; }
        public boolean canIssueGrant() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canSubmit() { return false; }
    }

    /** Generate at the independent verification boundary, not the signing device. */
    public static Challenge issue(Ceremony expected, Instant now) {
        byte[] nonce = new byte[32];
        RANDOM.nextBytes(nonce);
        return new Challenge(expected, HexFormat.of().formatHex(nonce),
                now.getEpochSecond(), Math.addExact(now.getEpochSecond(), 300));
    }

    public static byte[] canonicalBytes(Challenge challenge) {
        try {
            var bytes = new ByteArrayOutputStream();
            var c = challenge.ceremony();
            try (var out = new DataOutputStream(bytes)) {
                for (String field : new String[] {"DC_OFFLINE_CUSTODY_POSSESSION_V1",
                        c.projectId().toString(), c.requestId().toString(), c.keyId(),
                        c.keySha256(), c.ceremonySha256(), c.externalBundleSha256(),
                        challenge.nonce(), Long.toString(challenge.issuedAt()),
                        Long.toString(challenge.expiresAt())}) {
                    byte[] encoded = field.getBytes(StandardCharsets.US_ASCII);
                    out.writeInt(encoded.length);
                    out.write(encoded);
                }
            }
            return bytes.toByteArray();
        } catch (java.io.IOException impossible) {
            throw new IllegalStateException("Cannot encode challenge", impossible);
        }
    }

    /**
     * Expected challenge and ceremony must come from independent verifier
     * custody, not the response. A positive result is not one-time activation
     * evidence: a future activation transaction must durably consume the nonce.
     */
    public static Evidence verify(Challenge expected, Challenge returned,
            byte[] proposedSpki, String signatureBase64Url, Instant now) {
        try {
            if (expected == null || !expected.equals(returned) || now == null ||
                    now.getEpochSecond() < expected.issuedAt() ||
                    now.getEpochSecond() >= expected.expiresAt() ||
                    proposedSpki == null || proposedSpki.length != 44 ||
                    !Arrays.equals(SPKI_PREFIX, Arrays.copyOf(proposedSpki, SPKI_PREFIX.length)) ||
                    signatureBase64Url == null || !signatureBase64Url.matches("[A-Za-z0-9_-]{86}"))
                return new Evidence(false);
            byte[] spki = proposedSpki.clone();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(spki));
            if (!MessageDigest.isEqual(digest.getBytes(StandardCharsets.US_ASCII),
                    expected.ceremony().keySha256().getBytes(StandardCharsets.US_ASCII)))
                return new Evidence(false);
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
            if (!Arrays.equals(spki, key.getEncoded())) return new Evidence(false);
            byte[] signature = Base64.getUrlDecoder().decode(signatureBase64Url);
            if (signature.length != 64 ||
                    !Base64.getUrlEncoder().withoutPadding().encodeToString(signature).equals(signatureBase64Url))
                return new Evidence(false);
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(canonicalBytes(expected));
            return new Evidence(verifier.verify(signature));
        } catch (Exception rejected) {
            return new Evidence(false);
        }
    }

    private static boolean nonNil(UUID value) {
        return value != null && !value.equals(new UUID(0, 0));
    }
    private static boolean hash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
