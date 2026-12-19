package org.odk.platform.service;

import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/**
 * Internal signing boundary for evidence only. No Spring bean, endpoint, key
 * enrollment, persistent registration or operational grant is provided.
 * A future custody adapter must independently authenticate the key and enforce
 * revocation at issuance and consumption; no private key crosses this interface.
 */
public final class ExplicitMappingEvidenceSigner {
    private ExplicitMappingEvidenceSigner() { }

    record KeyScope(UUID projectId, String keyId, PublicKey publicKey,
                    Instant validFrom, Instant validUntil) {
        KeyScope {
            Objects.requireNonNull(projectId);
            Objects.requireNonNull(publicKey);
            Objects.requireNonNull(validFrom);
            Objects.requireNonNull(validUntil);
            if (projectId.equals(new UUID(0, 0)) || keyId == null ||
                    !keyId.matches("[A-Za-z0-9_.:-]{1,64}") ||
                    !validUntil.isAfter(validFrom)) {
                throw new IllegalArgumentException("Invalid signing key scope");
            }
        }
    }

    @FunctionalInterface
    public interface Custody {
        byte[] sign(UUID projectId, String keyId, byte[] canonicalEvidence)
                throws GeneralSecurityException;
    }

    static ExplicitMappingAuthorizationEnvelope.Scope deriveScope(
            ExplicitMappingAuthorizationContextService.Candidate candidate,
            KeyScope key, Instant now, Duration lifetime) {
        Objects.requireNonNull(candidate);
        Objects.requireNonNull(key);
        Objects.requireNonNull(now);
        Objects.requireNonNull(lifetime);
        if (now.getNano() != 0 || lifetime.getNano() != 0 ||
                lifetime.isZero() || lifetime.isNegative() ||
                lifetime.compareTo(Duration.ofMinutes(15)) > 0 ||
                !key.projectId().equals(candidate.projectId()) ||
                now.isBefore(key.validFrom()) || !now.isBefore(key.validUntil())) {
            throw new IllegalArgumentException("Invalid evidence signing context");
        }
        Instant expires = now.plus(lifetime);
        if (expires.isAfter(key.validUntil()) || expires.isAfter(candidate.consentExpiresAt())) {
            throw new IllegalArgumentException("Evidence exceeds key or attestation validity");
        }
        var manifest = candidate.manifest();
        var fields = manifest.rules().stream().map(rule ->
                new SignedMappingGrantVerifier.FieldRule(rule.targetPath(),
                        SignedMappingGrantVerifier.NativeType.valueOf(rule.type().name()))).toList();
        var identity = new SignedMappingGrantVerifier.Grant(
                UUID.randomUUID(), candidate.projectId(), candidate.workId(),
                candidate.recommendationId(), candidate.sourceSubmissionId(),
                candidate.targetFormVersionId(), candidate.originalReviewerId(),
                candidate.independentSignerId(), candidate.sourceInstanceId(),
                candidate.sourceXmlSha256(), manifest.sourceXFormSha256(),
                manifest.targetXFormSha256(), candidate.recommendationSha256(),
                key.keyId(), now, now, expires, fields);
        return new ExplicitMappingAuthorizationEnvelope.Scope(identity, manifest,
                candidate.intendedActorId(), candidate.endorsementSha256(),
                candidate.consentEvidenceSha256(), candidate.consentExpiresAt());
    }

    static ExplicitMappingAuthorizationEnvelope.Envelope signEvidence(
            ExplicitMappingAuthorizationContextService.Candidate candidate,
            KeyScope key, Instant now, Duration lifetime, Custody custody)
            throws GeneralSecurityException {
        Objects.requireNonNull(custody);
        var scope = deriveScope(candidate, key, now, lifetime);
        byte[] canonical = ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope);
        byte[] signature = custody.sign(key.projectId(), key.keyId(), canonical.clone());
        if (signature == null || signature.length != 64) {
            throw new GeneralSecurityException("Invalid custody signature");
        }
        // Detect wrong-key responses and mutated signing bytes before returning evidence.
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key.publicKey());
        verifier.update(canonical);
        if (!verifier.verify(signature)) {
            throw new GeneralSecurityException("Custody signature does not match trusted key");
        }
        return new ExplicitMappingAuthorizationEnvelope.Envelope(scope,
                Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
    }
}
