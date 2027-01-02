package org.odk.platform.service;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Independently pinned, short-lived signature EVIDENCE for one candidate
 * new image. This is never a historical transfer grant or submission authority.
 * Expected must be derived by a trusted caller from authenticated current
 * parent V2 scope, committed receipt, native revision and approval registry.
 * No issuer, registry, key activation, endpoint or persistence is installed.
 */
final class ExplicitNewImageApproval {
    private static final UUID ZERO = new UUID(0,0);
    private static final byte[] ED25519_SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");
    private static final String VERIFIED = "VERIFIED_NEW_IMAGE_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY";
    private static final String BLOCKED = "BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE";
    private ExplicitNewImageApproval() {}

    record Scope(UUID approvalId, String inventorySha256, String approvalEvidenceSha256, String policySha256,
                 String signingKeySha256, long issuedAt, long expiresAt) {
        Scope {
            require(approvalId != null && !approvalId.equals(ZERO));
            require(java.util.stream.Stream.of(inventorySha256, approvalEvidenceSha256, policySha256, signingKeySha256)
                    .allMatch(ExplicitNewImageApproval::validHash));
            require(!approvalEvidenceSha256.equals(policySha256) && !approvalEvidenceSha256.equals(inventorySha256));
            require(issuedAt >= 0 && issuedAt <= Long.MAX_VALUE - 120 &&
                    expiresAt > issuedAt && expiresAt <= issuedAt + 120);
        }
    }

    record Envelope(Scope scope, String signatureBase64Url) {
        Envelope {
            Objects.requireNonNull(scope);
            require(signatureBase64Url != null && signatureBase64Url.matches("[A-Za-z0-9_-]{86}"));
            byte[] bytes = Base64.getUrlDecoder().decode(signatureBase64Url);
            require(bytes.length == 64 && Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
                    .equals(signatureBase64Url));
        }
    }

    record Expected(ExplicitNewImageInventory.Binding binding, String path, String mime,
                    String scopeSha256, String signingKeySha256, String parentSigningKeySha256,
                    long parentNotBefore, long parentExpiresAt) {
        Expected {
            Objects.requireNonNull(binding);
            require(path != null && mime != null && validHash(scopeSha256) && validHash(signingKeySha256) &&
                    validHash(parentSigningKeySha256) && !signingKeySha256.equals(parentSigningKeySha256) &&
                    parentNotBefore >= 0 && parentExpiresAt > parentNotBefore);
        }
    }

    /**
     * A trusted caller must consult both actual parent committed-receipt state
     * and independent image approval/evidence/key vetoes. Unavailable fails
     * closed. A constant test callback is not a production veto provider.
     */
    @FunctionalInterface
    interface CurrentVeto {
        boolean isBlocked(ExplicitNewImageInventory.Binding expectedBinding, Scope scope) throws Exception;
    }

    record Evidence(String state) {
        boolean canReadHistoricalAnswers() { return false; }
        boolean canTransfer() { return false; }
        boolean canFinalize() { return false; }
        boolean canSubmit() { return false; }
    }

    static byte[] canonicalBytes(Scope scope) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                for (String field : List.of("DC_EXPLICIT_NEW_IMAGE_APPROVAL_V1", scope.approvalId().toString(),
                        scope.inventorySha256(), scope.approvalEvidenceSha256(), scope.policySha256(),
                        scope.signingKeySha256(), Long.toString(scope.issuedAt()), Long.toString(scope.expiresAt()))) {
                    byte[] encoded = field.getBytes(StandardCharsets.US_ASCII);
                    out.writeInt(encoded.length);
                    out.write(encoded);
                }
            }
            return bytes.toByteArray();
        } catch (java.io.IOException impossible) { throw new IllegalStateException(impossible); }
    }

    static Evidence inspect(Envelope envelope, Expected expected, PublicKey trustedKey,
                            long now, byte[] actualImage, CurrentVeto veto) {
        try {
            require(envelope != null && expected != null && trustedKey != null && veto != null);
            var scope = envelope.scope();
            require(now >= scope.issuedAt() && now < scope.expiresAt() &&
                    now >= expected.parentNotBefore() && now < expected.parentExpiresAt() &&
                    scope.issuedAt() >= expected.parentNotBefore() && scope.expiresAt() <= expected.parentExpiresAt());
            byte[] canonical = canonicalBytes(scope);
            require(sha256(canonical).equals(expected.scopeSha256()) &&
                    scope.signingKeySha256().equals(expected.signingKeySha256()));
            byte[] spki = trustedKey.getEncoded();
            if (spki != null) spki = spki.clone();
            require(spki != null && spki.length == ED25519_SPKI_PREFIX.length + 32 &&
                    Arrays.equals(Arrays.copyOf(spki, ED25519_SPKI_PREFIX.length), ED25519_SPKI_PREFIX) &&
                    sha256(spki).equals(expected.signingKeySha256()));
            // Verify the exact pinned SPKI, not the behavior of a caller-supplied key object.
            PublicKey pinned = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(pinned);
            verifier.update(canonical);
            require(verifier.verify(Base64.getUrlDecoder().decode(envelope.signatureBase64Url())));
            require(!veto.isBlocked(expected.binding(), scope));
            var inventory = ExplicitNewImageInventory.compute(expected.binding(), expected.path(), expected.mime(), actualImage);
            require(inventory.inventorySha256().equals(scope.inventorySha256()));
            // Recheck independent current state after validating actual media bytes.
            require(!veto.isBlocked(expected.binding(), scope));
            return new Evidence(VERIFIED);
        } catch (Exception rejected) {
            return new Evidence(BLOCKED);
        }
    }

    /**
     * Separate native target + signature candidate. Mapped paths must come
     * from the independently authenticated parent V2 scalar manifest. A
     * second exact inventory and current-veto check follows native parsing.
     * No production intake methods call this evidence-only entry point.
     */
    static Evidence inspectTarget(Envelope envelope, Expected expected, PublicKey trustedKey,
                                  long now, byte[] actualImage, String targetXForm,
                                  java.util.Set<String> manifestScalarPaths, CurrentVeto veto) {
        try {
            if (!VERIFIED.equals(inspect(envelope,expected,trustedKey,now,actualImage,veto).state()))
                return new Evidence(BLOCKED);
            if (!ExplicitNewImageTargetProbe.accepts(targetXForm,expected.binding().targetXFormSha256(),
                    expected.binding().target(),expected.path(),java.util.Set.copyOf(manifestScalarPaths)))
                return new Evidence(BLOCKED);
            if (!VERIFIED.equals(inspect(envelope,expected,trustedKey,now,actualImage,veto).state()))
                return new Evidence(BLOCKED);
            return new Evidence("VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY");
        } catch (Exception rejected) {
            return new Evidence(BLOCKED);
        }
    }

    /** Full content decode is separate from earlier framing evidence. */
    static Evidence inspectDecodedTarget(Envelope envelope, Expected expected, PublicKey trustedKey,
                                         long now, byte[] actualImage, String targetXForm,
                                         java.util.Set<String> manifestScalarPaths, CurrentVeto veto) {
        if (actualImage == null || actualImage.length < 12 ||
                actualImage.length > ExplicitNewImageContentProfile.MAX_BYTES) return new Evidence(BLOCKED);
        byte[] snapshot = actualImage.clone();
        try {
            if (!"VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY".equals(
                    inspectTarget(envelope,expected,trustedKey,now,snapshot,targetXForm,manifestScalarPaths,veto).state()))
                return new Evidence(BLOCKED);
            if (ExplicitNewImageContent.inspect(expected.mime(),snapshot) == null ||
                    !VERIFIED.equals(inspect(envelope,expected,trustedKey,now,snapshot,veto).state()))
                return new Evidence(BLOCKED);
            return new Evidence("VERIFIED_NEW_IMAGE_DECODED_TARGET_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY");
        } catch (Exception rejected) {
            return new Evidence(BLOCKED);
        } finally {
            Arrays.fill(snapshot,(byte)0);
        }
    }

    static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static boolean validHash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid new image approval evidence");
    }
}
