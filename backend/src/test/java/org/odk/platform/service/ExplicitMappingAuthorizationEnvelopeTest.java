package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitMappingAuthorizationEnvelopeTest {
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00Z");
    private static final String A = "a".repeat(64), B = "b".repeat(64), C = "c".repeat(64),
            D = "d".repeat(64), E = "e".repeat(64), F = "f".repeat(64);

    private final UUID actor = UUID.randomUUID();
    private final SignedMappingGrantVerifier.Grant identity = new SignedMappingGrantVerifier.Grant(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            "uuid:" + UUID.randomUUID(), A, B, C, D, "synthetic-test-key",
            NOW.minusSeconds(60), NOW.minusSeconds(30), NOW.plusSeconds(60),
            List.of(new SignedMappingGrantVerifier.FieldRule("/data/renamed",
                    SignedMappingGrantVerifier.NativeType.TEXT)));

    private ExplicitMappingManifest manifest(String source, String target) {
        return new ExplicitMappingManifest(identity.workId(), identity.sourceSubmissionId(),
                identity.targetFormVersionId(), B, C, List.of(new ExplicitMappingManifest.FieldRule(
                        source, target, ExplicitMappingManifest.ScalarType.TEXT)));
    }

    private ExplicitMappingAuthorizationEnvelope.Scope scope() {
        return new ExplicitMappingAuthorizationEnvelope.Scope(identity,
                manifest("/data/former", "/data/renamed"), actor, E, F, NOW.plusSeconds(120));
    }

    private SignedMappingGrantVerifier.ExpectedContext expectedIdentity() {
        return new SignedMappingGrantVerifier.ExpectedContext(identity.projectId(), identity.workId(),
                identity.recommendationId(), identity.sourceSubmissionId(), identity.targetFormVersionId(),
                identity.originalReviewerId(), identity.finalSignerId(), identity.sourceInstanceId(),
                A, B, C, D, identity.signingKeyId(), identity.fieldRules());
    }

    private ExplicitMappingAuthorizationEnvelope.Expected expected() {
        return new ExplicitMappingAuthorizationEnvelope.Expected(expectedIdentity(), scope().manifest(),
                actor, E, F, NOW.plusSeconds(120));
    }

    private static String sign(KeyPair pair, byte[] bytes) throws Exception {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
    }

    @Test void canonicalVectorMatchesAndroidFraming() throws Exception {
        var ids = java.util.stream.LongStream.rangeClosed(1, 10)
                .mapToObj(n -> new UUID(0, n)).toList();
        var typed = new SignedMappingGrantVerifier.Grant(ids.get(0), ids.get(1),
                ids.get(2), ids.get(3), ids.get(4), ids.get(5), ids.get(6), ids.get(7),
                "uuid:" + ids.get(9), A, B, C, D, "synthetic-key",
                Instant.ofEpochSecond(1790000000), Instant.ofEpochSecond(1790000001),
                Instant.ofEpochSecond(1790000060), List.of(new SignedMappingGrantVerifier.FieldRule(
                        "/data/renamed", SignedMappingGrantVerifier.NativeType.TEXT)));
        var explicit = new ExplicitMappingManifest(ids.get(2), ids.get(4), ids.get(5), B, C,
                List.of(new ExplicitMappingManifest.FieldRule("/data/former", "/data/renamed",
                        ExplicitMappingManifest.ScalarType.TEXT)));
        var scope = new ExplicitMappingAuthorizationEnvelope.Scope(typed, explicit, ids.get(8),
                E, F, Instant.ofEpochSecond(1790000120));
        byte[] bytes = ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope);
        assertEquals(1074, bytes.length);
        assertEquals("3c258bd81c8eaa65293caaceb9d6a4de7123ee2f703c5176eee28076f97669ed",
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
    }

    @Test void verifiesOnlyInertEvidenceAndNeverConveysRights() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var signed = new ExplicitMappingAuthorizationEnvelope.Envelope(scope(),
                sign(keys, ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope())));
        var evidence = ExplicitMappingAuthorizationEnvelope.inspect(signed, keys.getPublic(), expected(),
                NOW, (id, key, digest) -> {
                    assertEquals(identity.grantId(), id);
                    assertEquals(identity.signingKeyId(), key);
                    assertEquals(F, digest);
                    return false;
                });
        assertEquals("VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT", evidence.state());
        assertFalse(evidence.canReadHistoricalAnswers());
        assertFalse(evidence.canIssueGrant());
        assertFalse(evidence.canTransfer());
        assertFalse(evidence.canFinalize());
        assertFalse(evidence.canSubmit());
        assertThrows(IllegalArgumentException.class, () ->
                new ExplicitMappingAuthorizationEnvelope.Evidence(identity.grantId(), "invalid",
                        true, false, false, false, false));
        var v1 = new SignedMappingGrantVerifier.SignedGrant(identity, signed.signatureBase64Url());
        assertEquals("BLOCKED_BAD_SIGNATURE", SignedMappingGrantVerifier.inspect(v1,
                keys.getPublic(), expectedIdentity(), NOW, (id, key) -> false).state());
        var reverse = new ExplicitMappingAuthorizationEnvelope.Envelope(scope(),
                sign(keys, SignedMappingGrantVerifier.canonicalBytes(identity)));
        assertEquals("BLOCKED_BAD_SIGNATURE", ExplicitMappingAuthorizationEnvelope.inspect(
                reverse, keys.getPublic(), expected(), NOW, (id, key, digest) -> false).state());
    }

    @Test void rejectsTamperingAndIndependentlySourcedContextDrift() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String signature = sign(keys, ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope()));
        for (var altered : List.of(
                new ExplicitMappingAuthorizationEnvelope.Scope(identity,
                        manifest("/data/substitute", "/data/renamed"), actor, E, F, NOW.plusSeconds(120)),
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, scope().manifest(),
                        UUID.randomUUID(), E, F, NOW.plusSeconds(120)),
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, scope().manifest(),
                        actor, A, F, NOW.plusSeconds(120)),
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, scope().manifest(),
                        actor, E, A, NOW.plusSeconds(120)),
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, scope().manifest(),
                        actor, E, F, NOW.plusSeconds(121)))) {
            var tampered = new ExplicitMappingAuthorizationEnvelope.Envelope(altered, signature);
            assertEquals("BLOCKED_BAD_SIGNATURE", ExplicitMappingAuthorizationEnvelope.inspect(
                    tampered, keys.getPublic(), expected(), NOW, (id, key, digest) -> false).state());
            var resigned = new ExplicitMappingAuthorizationEnvelope.Envelope(altered,
                    sign(keys, ExplicitMappingAuthorizationEnvelope.canonicalBytes(altered)));
            assertEquals("BLOCKED_CONTEXT_OR_EVIDENCE_DRIFT", ExplicitMappingAuthorizationEnvelope.inspect(
                    resigned, keys.getPublic(), expected(), NOW, (id, key, digest) -> false).state());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, manifest("/data/former", "/data/other"),
                        actor, E, F, NOW.plusSeconds(120)));
        assertThrows(IllegalArgumentException.class, () ->
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, scope().manifest(),
                        actor, E, F, NOW.plusSeconds(59)));
        assertThrows(IllegalArgumentException.class, () ->
                new ExplicitMappingAuthorizationEnvelope.Scope(identity, scope().manifest(),
                        identity.finalSignerId(), E, F, NOW.plusSeconds(120)));
    }

    @Test void rejectsWrongKeyTimeRevocationAndUnavailableAuthority() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var foreign = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var signed = new ExplicitMappingAuthorizationEnvelope.Envelope(scope(),
                sign(keys, ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope())));
        assertEquals("BLOCKED_BAD_SIGNATURE", ExplicitMappingAuthorizationEnvelope.inspect(
                signed, foreign.getPublic(), expected(), NOW, (id, key, digest) -> false).state());
        for (Instant time : List.of(NOW.minusSeconds(31), NOW.plusSeconds(60))) {
            assertEquals("BLOCKED_NOT_YET_VALID_OR_EXPIRED", ExplicitMappingAuthorizationEnvelope.inspect(
                    signed, keys.getPublic(), expected(), time, (id, key, digest) -> false).state());
        }
        assertEquals("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED", ExplicitMappingAuthorizationEnvelope.inspect(
                signed, keys.getPublic(), expected(), NOW, (id, key, digest) -> true).state());
        assertEquals("BLOCKED_VETO_UNAVAILABLE", ExplicitMappingAuthorizationEnvelope.inspect(
                signed, keys.getPublic(), expected(), NOW, (id, key, digest) -> {
                    throw new IllegalStateException("synthetic unavailable authority");
                }).state());
        assertEquals("BLOCKED_MISSING_VERIFICATION_CONTEXT", ExplicitMappingAuthorizationEnvelope.inspect(
                signed, keys.getPublic(), expected(), NOW, null).state());
    }
}
