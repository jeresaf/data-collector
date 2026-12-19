package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ExplicitMappingEvidenceSignerTest {
    private static final Instant NOW = Instant.ofEpochSecond(1790000000);
    private static UUID id(long n) { return new UUID(0, n); }
    private static String hash(String c) { return c.repeat(64); }

    private static ExplicitMappingAuthorizationContextService.Candidate candidate() {
        var manifest = new ExplicitMappingManifest(id(2), id(4), id(5), hash("b"), hash("c"),
                List.of(new ExplicitMappingManifest.FieldRule("/data/former", "/data/renamed",
                        ExplicitMappingManifest.ScalarType.TEXT)));
        return new ExplicitMappingAuthorizationContextService.Candidate(
                id(1), id(2), id(3), id(4), id(5), id(6), id(7), id(8),
                "uuid:" + id(9), hash("a"), hash("d"), manifest, hash("e"), hash("f"),
                NOW.plusSeconds(120));
    }

    private static ExplicitMappingEvidenceSigner.KeyScope key(UUID project, KeyPair pair) {
        return new ExplicitMappingEvidenceSigner.KeyScope(project, "synthetic-key", pair.getPublic(),
                NOW.minusSeconds(10), NOW.plusSeconds(180));
    }

    private static byte[] sign(KeyPair pair, byte[] bytes) throws GeneralSecurityException {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(bytes);
        return signer.sign();
    }

    @Test void signsExactDerivedScopeWithoutOperationalRights() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var c = candidate();
        var envelope = ExplicitMappingEvidenceSigner.signEvidence(c, key(id(1), pair), NOW,
                Duration.ofSeconds(60), (project, keyId, bytes) -> {
                    assertEquals(id(1), project);
                    assertEquals("synthetic-key", keyId);
                    return sign(pair, bytes);
                });
        var scope = envelope.scope();
        assertEquals(c.manifest(), scope.manifest());
        assertEquals(c.intendedActorId(), scope.intendedActorId());
        assertEquals(c.endorsementSha256(), scope.endorsementSha256());
        assertEquals(c.consentEvidenceSha256(), scope.consentEvidenceSha256());
        assertEquals(NOW.plusSeconds(60), scope.identity().expiresAt());
        assertEquals(c.sourceXmlSha256(), scope.identity().sourceXmlSha256());
        assertFalse(c.canIssueGrant());
        assertFalse(c.canReadHistoricalAnswers());
        assertFalse(c.canTransfer());
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(pair.getPublic());
        verifier.update(ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope));
        assertTrue(verifier.verify(java.util.Base64.getUrlDecoder().decode(envelope.signatureBase64Url())));
    }

    @Test void refusesWrongProjectOrExcessLifetimeBeforeCustody() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        ExplicitMappingEvidenceSigner.Custody forbidden = (p, k, b) -> {
            fail("Custody must not be called"); return null;
        };
        assertThrows(IllegalArgumentException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                candidate(), key(id(99), pair), NOW, Duration.ofSeconds(60), forbidden));
        assertThrows(IllegalArgumentException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                candidate(), key(id(1), pair), NOW, Duration.ofSeconds(121), forbidden));
        assertThrows(IllegalArgumentException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                candidate(), key(id(1), pair), NOW, Duration.ZERO, forbidden));
        assertThrows(IllegalArgumentException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                candidate(), key(id(1), pair), NOW.minusSeconds(11), Duration.ofSeconds(60), forbidden));
    }

    @Test void rejectsWrongKeyMalformedSignatureAndUnavailableCustody() throws Exception {
        var generator = KeyPairGenerator.getInstance("Ed25519");
        var pair = generator.generateKeyPair();
        var other = generator.generateKeyPair();
        var c = candidate();
        var k = key(id(1), pair);
        var ttl = Duration.ofSeconds(60);
        assertThrows(GeneralSecurityException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                c, k, NOW, ttl, (p, i, b) -> sign(other, b)));
        assertThrows(GeneralSecurityException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                c, k, NOW, ttl, (p, i, b) -> new byte[63]));
        assertThrows(GeneralSecurityException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                c, k, NOW, ttl, (p, i, b) -> { throw new GeneralSecurityException("Unavailable"); }));
        assertThrows(GeneralSecurityException.class, () -> ExplicitMappingEvidenceSigner.signEvidence(
                c, k, NOW, ttl, (p, i, b) -> { b[0] ^= 1; return sign(pair, b); }));
    }
}
