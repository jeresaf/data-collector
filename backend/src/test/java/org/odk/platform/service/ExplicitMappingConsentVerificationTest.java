package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.odk.platform.service.ExplicitMappingConsentVerification.*;

class ExplicitMappingConsentVerificationTest {
    private static final Instant NOW = Instant.parse("2026-12-14T08:00:00Z");
    private static UUID id(long n) { return new UUID(0, n); }
    private static String hash(String c) { return c.repeat(64); }
    private static Scope scope(UUID project, UUID actor) {
        return new Scope(project, id(2), id(3), id(4), id(5), actor, hash("a"), hash("b"));
    }
    private static final Scope EXPECTED = scope(id(1), id(6));
    private static Finding finding(Scope scope, Disposition disposition, String subject, String evidence,
                                   Instant verified, Instant expiry) {
        return new Finding(scope, disposition, subject, evidence, verified, expiry);
    }
    private static Result inspect(Finding f) {
        return ExplicitMappingConsentVerification.inspect(EXPECTED, NOW, NOW.plusSeconds(120),
                s -> Optional.of(f));
    }
    private static Finding valid(Scope scope, Disposition disposition) {
        return finding(scope, disposition, hash("c"), hash("d"), NOW.minusSeconds(10), NOW.plusSeconds(60));
    }

    @Test void recognizesIndependentEvidenceOnly() {
        assertEquals(Result.VERIFIED_EVIDENCE_ONLY, inspect(valid(EXPECTED, Disposition.VERIFIED)));
    }

    @Test void rejectsDifferentProjectActorAndManifest() {
        assertEquals(Result.BLOCKED_SCOPE, inspect(valid(scope(id(99), id(6)), Disposition.VERIFIED)));
        assertEquals(Result.BLOCKED_SCOPE, inspect(valid(scope(id(1), id(99)), Disposition.VERIFIED)));
        var altered = new Scope(id(1), id(2), id(3), id(4), id(5), id(6), hash("e"), hash("b"));
        assertEquals(Result.BLOCKED_SCOPE, inspect(valid(altered, Disposition.VERIFIED)));
    }

    @Test void blocksEveryNonVerifiedDisposition() {
        for (var disposition : new Disposition[]{Disposition.DENIED, Disposition.WITHDRAWN, Disposition.UNVERIFIABLE})
            assertEquals(Result.BLOCKED_DISPOSITION, inspect(valid(EXPECTED, disposition)));
        assertEquals(Result.BLOCKED_DISPOSITION, inspect(valid(EXPECTED, null)));
    }

    @Test void attestationCannotServeAsIndependentEvidence() {
        assertEquals(Result.BLOCKED_MISSING, inspect(finding(EXPECTED, Disposition.VERIFIED,
                hash("c"), EXPECTED.attestationSha256(), NOW, NOW.plusSeconds(60))));
        assertEquals(Result.BLOCKED_MISSING, inspect(finding(EXPECTED, Disposition.VERIFIED,
                null, hash("d"), NOW, NOW.plusSeconds(60))));
    }

    @Test void rejectsFutureVerificationExpiryAndOutlivingAttestation() {
        assertEquals(Result.BLOCKED_TIME, inspect(finding(EXPECTED, Disposition.VERIFIED,
                hash("c"), hash("d"), NOW.plusSeconds(1), NOW.plusSeconds(60))));
        assertEquals(Result.BLOCKED_TIME, inspect(finding(EXPECTED, Disposition.VERIFIED,
                hash("c"), hash("d"), NOW.minusSeconds(1), NOW)));
        assertEquals(Result.BLOCKED_TIME, inspect(finding(EXPECTED, Disposition.VERIFIED,
                hash("c"), hash("d"), NOW, NOW.plusSeconds(121))));
        assertEquals(Result.BLOCKED_TIME, ExplicitMappingConsentVerification.inspect(EXPECTED, NOW, NOW,
                s -> { fail("Expired attestation must not invoke verifier"); return Optional.empty(); }));
    }

    @Test void failsClosedWhenVerifierMissingOrUnavailable() {
        assertEquals(Result.BLOCKED_MISSING, ExplicitMappingConsentVerification.inspect(
                EXPECTED, NOW, NOW.plusSeconds(120), null));
        assertEquals(Result.BLOCKED_MISSING, ExplicitMappingConsentVerification.inspect(
                EXPECTED, NOW, NOW.plusSeconds(120), s -> Optional.empty()));
        assertEquals(Result.BLOCKED_UNAVAILABLE, ExplicitMappingConsentVerification.inspect(
                EXPECTED, NOW, NOW.plusSeconds(120), s -> { throw new IllegalStateException("Unavailable"); }));
    }

    @Test void scopeRejectsMissingIdentityAndMalformedDigest() {
        assertThrows(IllegalArgumentException.class, () -> scope(null, id(6)));
        assertThrows(IllegalArgumentException.class, () -> scope(id(1), new UUID(0, 0)));
        assertThrows(IllegalArgumentException.class, () -> new Scope(id(1), id(2), id(3), id(4),
                id(5), id(6), "invalid", hash("b")));
    }
}
