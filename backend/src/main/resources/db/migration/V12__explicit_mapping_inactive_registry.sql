-- Explicit-envelope evidence registry, separate from destination-only V1.
-- Starts empty. No issuer, private key, enrollment API or answer access.
CREATE TABLE typed_mapping_explicit_grant_registry (
    grant_id UUID PRIMARY KEY,
    recommendation_id UUID NOT NULL UNIQUE REFERENCES typed_mapping_explicit_endorsements(recommendation_id),
    signing_key_id VARCHAR(64) NOT NULL REFERENCES typed_mapping_trust_keys(key_id),
    canonical_envelope_sha256 VARCHAR(64) NOT NULL,
    signature_sha256 VARCHAR(64) NOT NULL,
    registered_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE typed_mapping_explicit_grant_revocations (
    grant_id UUID PRIMARY KEY REFERENCES typed_mapping_explicit_grant_registry(grant_id),
    revoked_by UUID NOT NULL REFERENCES users(id),
    reason VARCHAR(64) NOT NULL CHECK
        (reason IN ('SECURITY','CONSENT_WITHDRAWN','SCHEMA_DRIFT',
         'WORK_CANCELLED','SOURCE_CHANGED','SIGNER_REVOKED')),
    revoked_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
