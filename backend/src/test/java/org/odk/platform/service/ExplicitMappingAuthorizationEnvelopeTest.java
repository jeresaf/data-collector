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

    private ExplicitMappingConsentBoundEnvelope.Scope v2Scope() {
        return new ExplicitMappingConsentBoundEnvelope.Scope(scope(),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B,
                        "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(90)));
    }

    @Test void consentBoundV2SeparatesSignatureDomainsAndRejectsWrongKey() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var foreign = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var v2 = v2Scope();
        var signed = new ExplicitMappingConsentBoundEnvelope.Envelope(v2,
                sign(keys, ExplicitMappingConsentBoundEnvelope.canonicalBytes(v2)));
        assertTrue(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                signed, v2, keys.getPublic(), NOW));
        assertFalse(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                signed, v2, foreign.getPublic(), NOW));
        var substituted = new ExplicitMappingConsentBoundEnvelope.Envelope(v2,
                sign(keys, ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope())));
        assertFalse(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                substituted, v2, keys.getPublic(), NOW));
        var reverse = new ExplicitMappingAuthorizationEnvelope.Envelope(scope(), signed.signatureBase64Url());
        assertEquals("BLOCKED_BAD_SIGNATURE", ExplicitMappingAuthorizationEnvelope.inspect(
                reverse, keys.getPublic(), expected(), NOW, (id, key, digest) -> false).state());
    }

    @Test void consentBoundV2RejectsEveryChangedConsentFieldEvenWhenResigned() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var v2 = v2Scope();
        var signed = new ExplicitMappingConsentBoundEnvelope.Envelope(v2,
                sign(keys, ExplicitMappingConsentBoundEnvelope.canonicalBytes(v2)));
        for (var binding : List.of(
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(C, B, "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(90)),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, C, "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(90)),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B, "other-verifier", NOW.minusSeconds(90), NOW.plusSeconds(90)),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B, "synthetic-verifier", NOW.minusSeconds(91), NOW.plusSeconds(90)),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B, "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(91)))) {
            var altered = new ExplicitMappingConsentBoundEnvelope.Scope(scope(), binding);
            assertFalse(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                    new ExplicitMappingConsentBoundEnvelope.Envelope(altered, signed.signatureBase64Url()),
                    altered, keys.getPublic(), NOW));
            assertFalse(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                    new ExplicitMappingConsentBoundEnvelope.Envelope(altered,
                            sign(keys, ExplicitMappingConsentBoundEnvelope.canonicalBytes(altered))),
                    v2, keys.getPublic(), NOW));
        }
    }

    @Test void consentBoundV2RequiresIndependentEvidenceAndBoundedValidity() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var v2 = v2Scope();
        var signed = new ExplicitMappingConsentBoundEnvelope.Envelope(v2,
                sign(keys, ExplicitMappingConsentBoundEnvelope.canonicalBytes(v2)));
        for (Instant time : List.of(NOW.minusSeconds(31), NOW.plusSeconds(60), NOW.plusSeconds(90))) {
            assertFalse(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                    signed, v2, keys.getPublic(), time));
        }
        assertTrue(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                signed, v2, keys.getPublic(), NOW.plusSeconds(59)));
        assertFalse(ExplicitMappingConsentBoundEnvelope.matchesSignatureEvidence(
                signed, null, keys.getPublic(), NOW));
        assertThrows(IllegalArgumentException.class, () -> new ExplicitMappingConsentBoundEnvelope.Scope(scope(),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, F, "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(90))));
        assertThrows(IllegalArgumentException.class, () -> new ExplicitMappingConsentBoundEnvelope.Scope(scope(),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B, "synthetic-verifier", NOW.minusSeconds(59), NOW.plusSeconds(90))));
        assertThrows(IllegalArgumentException.class, () -> new ExplicitMappingConsentBoundEnvelope.Scope(scope(),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B, "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(59))));
        assertThrows(IllegalArgumentException.class, () -> new ExplicitMappingConsentBoundEnvelope.Scope(scope(),
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding(A, B, "synthetic-verifier", NOW.minusSeconds(90), NOW.plusSeconds(121))));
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
        var consentBound = new ExplicitMappingConsentBoundEnvelope.Scope(scope,
                new ExplicitMappingConsentBoundEnvelope.ConsentBinding("8".repeat(64), "7".repeat(64),
                        "synthetic-verifier", Instant.ofEpochSecond(1789999990), Instant.ofEpochSecond(1790000090)));
        byte[] v2Bytes = ExplicitMappingConsentBoundEnvelope.canonicalBytes(consentBound);
        assertEquals(1296, v2Bytes.length);
        assertEquals("c0b7920296287c3847f8819675851aacfdcb9cb7ebce430a333c1f208693da6d",
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(v2Bytes)));

        // Same literal receipt and non-ASCII value as the Android V1
        // delivery commitment vector; no private key or real data involved.
        var deliveryEnvelope = new ExplicitMappingConsentBoundEnvelope.Envelope(consentBound,
                Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]));
        var deliveryReceipt = new ExplicitMappingConsumptionService.Receipt(
                new UUID(0, 11), ids.get(0), ids.get(3), new UUID(0, 12));
        var answers = java.util.Map.of("/data/renamed", " synthetic café ");
        String deliveryHash = ExplicitMappingRestrictedDeliveryCandidate.commitment(
                deliveryEnvelope, deliveryReceipt, answers);
        assertEquals("c29461bd87c55e3e898cb113f334c461c523e6c92923b842483a1924bbee9d6e", deliveryHash);
        byte[] deliveryFrame = ExplicitMappingRestrictedDeliveryCandidate.wireFrame(
                deliveryEnvelope, deliveryReceipt, answers);
        assertEquals(deliveryHash, java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(deliveryFrame)));
        try (var wire = new java.io.DataInputStream(new java.io.ByteArrayInputStream(deliveryFrame))) {
            assertEquals("DATA_COLLECTOR_RESTRICTED_DELIVERY_CANDIDATE_V1",
                    new String(wire.readNBytes(wire.readInt()), java.nio.charset.StandardCharsets.US_ASCII));
            assertArrayEquals(v2Bytes, wire.readNBytes(wire.readInt()));
            assertArrayEquals(new byte[64], wire.readNBytes(wire.readInt()));
            assertEquals(deliveryReceipt.receiptId().toString(),
                    new String(wire.readNBytes(wire.readInt()), java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals(deliveryReceipt.requestId().toString(),
                    new String(wire.readNBytes(wire.readInt()), java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals(1, wire.readInt());
            for (String expected : List.of("/data/renamed", "TEXT", " synthetic café "))
                assertEquals(expected, new String(wire.readNBytes(wire.readInt()),
                        java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(-1,wire.read());
        }
        assertNotEquals(deliveryHash, ExplicitMappingRestrictedDeliveryCandidate.commitment(
                deliveryEnvelope, deliveryReceipt, java.util.Map.of("/data/renamed", "changed")));
        var changedRequest = new ExplicitMappingConsumptionService.Receipt(
                deliveryReceipt.receiptId(), deliveryReceipt.grantId(),
                deliveryReceipt.recommendationId(), new UUID(0, 13));
        assertNotEquals(deliveryHash, ExplicitMappingRestrictedDeliveryCandidate.commitment(
                deliveryEnvelope, changedRequest, answers));
        for (String invalid : List.of("", "   ", String.valueOf((char) 0x00a0), "x".repeat(16_385), String.valueOf((char) 0xd800))) {
            assertThrows(IllegalArgumentException.class, () -> ExplicitMappingRestrictedDeliveryCandidate.commitment(
                    deliveryEnvelope, deliveryReceipt, java.util.Map.of("/data/renamed", invalid)));
        }
        assertThrows(IllegalArgumentException.class, () -> ExplicitMappingRestrictedDeliveryCandidate.commitment(
                deliveryEnvelope, deliveryReceipt, java.util.Map.of()));
        assertThrows(IllegalArgumentException.class, () -> ExplicitMappingRestrictedDeliveryCandidate.commitment(
                deliveryEnvelope, deliveryReceipt, java.util.Map.of("/data/renamed", "ok", "/data/extra", "hidden")));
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
