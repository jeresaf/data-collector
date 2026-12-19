package org.odk.platform.service;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Inert boundary for independently verified consent. An external attestation
 * or a signed mapping envelope is not sufficient to satisfy this contract.
 * No production verifier, endpoint, persistence or permission is installed.
 */
public final class ExplicitMappingConsentVerification {
    private ExplicitMappingConsentVerification() { }

    public record Scope(UUID projectId, UUID recommendationId, UUID workId,
                 UUID sourceSubmissionId, UUID targetFormVersionId,
                 UUID intendedActorId, String manifestSha256,
                 String attestationSha256) {
        public Scope {
            for (UUID id : new UUID[]{projectId, recommendationId, workId,
                    sourceSubmissionId, targetFormVersionId, intendedActorId}) {
                if (id == null || id.equals(new UUID(0, 0)))
                    throw new IllegalArgumentException("Exact consent scope required");
            }
            if (!hash(manifestSha256) || !hash(attestationSha256))
                throw new IllegalArgumentException("Exact evidence fingerprints required");
        }
    }

    public enum Disposition { VERIFIED, DENIED, WITHDRAWN, UNVERIFIABLE }

    /**
     * Returned only by an independently trusted verifier, never constructed
     * from an HTTP request or an administrator's external attestation alone.
     * Subject is an opaque verified reference, not an assumed submitter ID.
     */
    public record Finding(Scope scope, Disposition disposition, String subjectReferenceSha256,
                   String verificationEvidenceSha256, Instant verifiedAt, Instant expiresAt) { }

    @FunctionalInterface
    public interface Verifier {
        Optional<Finding> inspect(Scope expected) throws Exception;
    }

    enum Result { VERIFIED_EVIDENCE_ONLY, BLOCKED_MISSING, BLOCKED_SCOPE,
                  BLOCKED_DISPOSITION, BLOCKED_TIME, BLOCKED_UNAVAILABLE }

    static Result inspect(Scope expected, Instant now, Instant attestationExpiry, Verifier verifier) {
        if (expected == null || now == null || attestationExpiry == null || verifier == null)
            return Result.BLOCKED_MISSING;
        if (!now.isBefore(attestationExpiry)) return Result.BLOCKED_TIME;
        try {
            var found = verifier.inspect(expected);
            if (found == null || found.isEmpty()) return Result.BLOCKED_MISSING;
            var f = found.get();
            if (!Objects.equals(expected, f.scope())) return Result.BLOCKED_SCOPE;
            if (f.disposition() != Disposition.VERIFIED) return Result.BLOCKED_DISPOSITION;
            if (!hash(f.subjectReferenceSha256()) || !hash(f.verificationEvidenceSha256()) ||
                    f.verificationEvidenceSha256().equals(expected.attestationSha256()))
                return Result.BLOCKED_MISSING;
            if (f.verifiedAt() == null || f.expiresAt() == null ||
                    f.verifiedAt().isAfter(now) || !now.isBefore(f.expiresAt()) ||
                    f.expiresAt().isAfter(attestationExpiry))
                return Result.BLOCKED_TIME;
            return Result.VERIFIED_EVIDENCE_ONLY;
        } catch (Exception unavailable) {
            return Result.BLOCKED_UNAVAILABLE;
        }
    }

    private static boolean hash(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }
}
