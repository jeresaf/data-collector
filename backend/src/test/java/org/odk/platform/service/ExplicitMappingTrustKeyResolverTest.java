package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExplicitMappingTrustKeyResolverTest {
    private static final UUID PROJECT = new UUID(0, 1);
    private static final Instant NOW = Instant.ofEpochSecond(1790000000);

    @Test void acceptsCanonicalEd25519OnlyInsideValidityWindow() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        var from = NOW.minusSeconds(60);
        var until = NOW.plusSeconds(60);
        var resolved = ExplicitMappingTrustKeyResolver.decode(
                PROJECT, "test-key", key.getEncoded(), from, until, NOW).orElseThrow();
        assertEquals(PROJECT, resolved.projectId());
        assertEquals("test-key", resolved.keyId());
        assertArrayEquals(key.getEncoded(), resolved.publicKey().getEncoded());
        assertTrue(ExplicitMappingTrustKeyResolver.decode(
                PROJECT, "test-key", key.getEncoded(), from, until, from).isPresent());
        assertTrue(ExplicitMappingTrustKeyResolver.decode(
                PROJECT, "test-key", key.getEncoded(), from, until, until).isEmpty());
        assertTrue(ExplicitMappingTrustKeyResolver.decode(
                PROJECT, "test-key", key.getEncoded(), from, until, from.minusSeconds(1)).isEmpty());
    }

    @Test void rejectsMalformedAndNonEd25519Keys() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        var wrongAlgorithm = key.clone();
        wrongAlgorithm[8] = 0x71;
        for (byte[] invalid : new byte[][] {null, new byte[43], new byte[45], wrongAlgorithm}) {
            assertTrue(ExplicitMappingTrustKeyResolver.decode(
                    PROJECT, "test-key", invalid, NOW.minusSeconds(1), NOW.plusSeconds(1), NOW).isEmpty());
        }
        assertTrue(ExplicitMappingTrustKeyResolver.decode(
                PROJECT, "invalid key", key, NOW.minusSeconds(1), NOW.plusSeconds(1), NOW).isEmpty());
    }

    @Test void rejectsInvalidQueriesBeforeDatabaseAccess() {
        var jdbc = mock(JdbcTemplate.class);
        var resolver = new ExplicitMappingTrustKeyResolver(jdbc);
        assertTrue(resolver.resolve(null, "test-key", NOW).isEmpty());
        assertTrue(resolver.resolve(new UUID(0, 0), "test-key", NOW).isEmpty());
        assertTrue(resolver.resolve(PROJECT, "invalid key", NOW).isEmpty());
        assertTrue(resolver.resolve(PROJECT, "test-key", null).isEmpty());
        verifyNoInteractions(jdbc);
    }
}
