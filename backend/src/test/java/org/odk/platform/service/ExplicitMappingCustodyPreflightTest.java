package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitMappingCustodyPreflightTest {
    @Test void exactIndependentCeremonyAndFreshChallengeAreRequired() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var wrong = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] spki = key.getPublic().getEncoded();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(spki));
        var ceremony = new ExplicitMappingCustodyPreflight.Ceremony(UUID.randomUUID(),
                UUID.randomUUID(), "synthetic-ceremony-key", hash, "a".repeat(64), "b".repeat(64));
        Instant now = Instant.ofEpochSecond(1790000000);
        var challenge = ExplicitMappingCustodyPreflight.issue(ceremony, now);
        var other = ExplicitMappingCustodyPreflight.issue(ceremony, now);
        assertNotEquals(challenge.nonce(), other.nonce());
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(ExplicitMappingCustodyPreflight.canonicalBytes(challenge));
        String signed = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        var proof = ExplicitMappingCustodyPreflight.verify(challenge, challenge, spki, signed, now);
        assertTrue(proof.proofOfPossession());
        assertFalse(proof.independentlyAttested());
        assertFalse(proof.trustedKeyRegistered());
        assertFalse(proof.canIssueGrant());
        assertFalse(proof.canTransfer());
        assertFalse(proof.canSubmit());
        assertFalse(ExplicitMappingCustodyPreflight.verify(challenge, other, spki, signed, now).proofOfPossession());
        assertFalse(ExplicitMappingCustodyPreflight.verify(other, other, spki, signed, now).proofOfPossession());
        assertFalse(ExplicitMappingCustodyPreflight.verify(challenge, challenge, wrong.getPublic().getEncoded(),
                signed, now).proofOfPossession());
        assertFalse(ExplicitMappingCustodyPreflight.verify(challenge, challenge, spki, signed + "=", now).proofOfPossession());
        assertFalse(ExplicitMappingCustodyPreflight.verify(challenge, challenge, spki, signed,
                now.plusSeconds(300)).proofOfPossession());
        assertFalse(ExplicitMappingCustodyPreflight.verify(challenge, challenge, spki, signed,
                now.minusSeconds(1)).proofOfPossession());
        var substituted = new ExplicitMappingCustodyPreflight.Ceremony(ceremony.projectId(),
                ceremony.requestId(), ceremony.keyId(), hash, "a".repeat(64), "c".repeat(64));
        var changed = new ExplicitMappingCustodyPreflight.Challenge(substituted, challenge.nonce(),
                challenge.issuedAt(), challenge.expiresAt());
        assertFalse(ExplicitMappingCustodyPreflight.verify(changed, changed, spki, signed, now).proofOfPossession());
        assertThrows(IllegalArgumentException.class, () -> new ExplicitMappingCustodyPreflight.Challenge(
                ceremony, challenge.nonce(), challenge.issuedAt(), challenge.expiresAt()+1));
    }
}
