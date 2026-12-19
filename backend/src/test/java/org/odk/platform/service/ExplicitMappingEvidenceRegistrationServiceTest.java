package org.odk.platform.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ExplicitMappingEvidenceRegistrationServiceTest {
    private static UUID id(long n) { return new UUID(0, n); }
    private static String hash(String c) { return c.repeat(64); }
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ExplicitMappingAuthorizationContextService contexts =
            mock(ExplicitMappingAuthorizationContextService.class);
    private final ExplicitMappingTrustKeyResolver keys = mock(ExplicitMappingTrustKeyResolver.class);
    private final ExplicitMappingEvidenceRegistrationService service =
            new ExplicitMappingEvidenceRegistrationService(jdbc, contexts, keys);
    private final UUID project = id(1), work = id(2), recommendation = id(3);
    private final ExplicitMappingManifest manifest = new ExplicitMappingManifest(work, id(4), id(5),
            hash("b"), hash("c"), List.of(new ExplicitMappingManifest.FieldRule(
            "/data/former", "/data/renamed", ExplicitMappingManifest.ScalarType.TEXT)));
    private final ExplicitMappingConsentEvidenceService.Scope scope =
            new ExplicitMappingConsentEvidenceService.Scope(manifest, hash("e"));
    private ExplicitMappingAuthorizationContextService.Candidate candidate;
    private ExplicitMappingEvidenceSigner.KeyScope key;
    private KeyPair pair;

    @BeforeEach
    void setup() throws Exception {
        var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        key = new ExplicitMappingEvidenceSigner.KeyScope(project, "synthetic", pair.getPublic(),
                now.minusSeconds(60), now.plusSeconds(600));
        candidate = new ExplicitMappingAuthorizationContextService.Candidate(project, work, recommendation,
                id(4), id(5), id(6), id(7), id(8), "uuid:" + id(9), hash("a"), hash("d"),
                manifest, hash("e"), hash("f"), now.plusSeconds(600));
        when(jdbc.query(contains("FOR UPDATE"), org.mockito.ArgumentMatchers.<RowMapper<UUID>>any(),
                eq(work), eq(project))).thenReturn(List.of(work));
        when(jdbc.query(contains("FROM typed_mapping_trust_keys"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(project), eq("synthetic")))
                .thenReturn(List.of("synthetic"));
        when(jdbc.queryForObject(contains("COUNT(*) FROM typed_mapping_explicit_grant_registry"),
                eq(Integer.class), eq(recommendation))).thenReturn(0);
        when(contexts.inspect(project, work, recommendation, "auth", scope)).thenReturn(candidate);
        when(keys.resolve(eq(project), eq("synthetic"), any(Instant.class))).thenReturn(Optional.of(key));
        when(jdbc.update(contains("INSERT INTO typed_mapping_explicit_grant_registry"),
                any(UUID.class), eq(recommendation), eq("synthetic"), anyString(), anyString())).thenReturn(1);
    }

    private byte[] sign(UUID project, String keyId, byte[] bytes) throws GeneralSecurityException {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(bytes);
        return signer.sign();
    }

    private ExplicitMappingAuthorizationEnvelope.Envelope register(ExplicitMappingEvidenceSigner.Custody custody)
            throws GeneralSecurityException {
        return service.register(project, work, recommendation, "auth", scope, "synthetic",
                Duration.ofSeconds(60), custody);
    }

    private static String digest(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private void noInsert() {
        verify(jdbc, never()).update(contains("INSERT INTO typed_mapping_explicit_grant_registry"),
                any(UUID.class), any(UUID.class), anyString(), anyString(), anyString());
    }

    @Test void registersExactFingerprintsAfterRecheckingContextAndKey() throws Exception {
        var envelope = register(this::sign);
        verify(contexts, times(2)).inspect(project, work, recommendation, "auth", scope);
        verify(keys, times(2)).resolve(eq(project), eq("synthetic"), any(Instant.class));
        verify(jdbc).update(contains("INSERT INTO typed_mapping_explicit_grant_registry"),
                eq(envelope.scope().identity().grantId()), eq(recommendation), eq("synthetic"),
                eq(digest(ExplicitMappingAuthorizationEnvelope.canonicalBytes(envelope.scope()))),
                eq(digest(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()))));
        assertEquals(candidate.intendedActorId(), envelope.scope().intendedActorId());
        assertFalse(candidate.canTransfer());
    }

    @Test void rejectsDuplicateBeforeCustody() {
        when(jdbc.queryForObject(contains("COUNT(*) FROM typed_mapping_explicit_grant_registry"),
                eq(Integer.class), eq(recommendation))).thenReturn(1);
        assertThrows(IllegalStateException.class, () -> register((p, k, b) -> {
            fail("Duplicate must not call custody"); return null;
        }));
        noInsert();
        verifyNoInteractions(keys);
    }

    @Test void signingFailureDoesNotInsert() {
        assertThrows(GeneralSecurityException.class, () -> register((p, k, b) -> {
            throw new GeneralSecurityException("Synthetic custody failure");
        }));
        noInsert();
    }

    @Test void unavailableOrRevokedKeyAfterSigningDoesNotInsert() {
        when(keys.resolve(eq(project), eq("synthetic"), any(Instant.class)))
                .thenReturn(Optional.of(key), Optional.empty());
        assertThrows(IllegalStateException.class, () -> register(this::sign));
        noInsert();
    }

    @Test void keyLockUnavailableAfterCustodyDoesNotInsert() {
        when(jdbc.query(contains("FROM typed_mapping_trust_keys"),
                org.mockito.ArgumentMatchers.<RowMapper<String>>any(), eq(project), eq("synthetic")))
                .thenReturn(List.of());
        assertThrows(IllegalStateException.class, () -> register(this::sign));
        noInsert();
        verify(keys, times(1)).resolve(eq(project), eq("synthetic"), any(Instant.class));
    }

    @Test void withdrawnOrDeniedContextAfterSigningDoesNotInsert() {
        when(contexts.inspect(project, work, recommendation, "auth", scope))
                .thenReturn(candidate).thenThrow(new IllegalStateException("Synthetic withdrawal"));
        assertThrows(IllegalStateException.class, () -> register(this::sign));
        noInsert();
    }

    @Test void nonReadyWorkDoesNotReachContextOrCustody() {
        when(jdbc.query(contains("FOR UPDATE"), org.mockito.ArgumentMatchers.<RowMapper<UUID>>any(),
                eq(work), eq(project))).thenReturn(List.of());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> register(this::sign));
        verifyNoInteractions(contexts, keys);
        noInsert();
    }
}
