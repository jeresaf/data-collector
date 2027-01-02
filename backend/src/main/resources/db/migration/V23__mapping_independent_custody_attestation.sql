-- Independent custody attestation evidence only; no trusted key backfill.
CREATE TABLE typed_mapping_custody_attestations (
    request_id UUID PRIMARY KEY REFERENCES typed_mapping_custody_possessions(request_id),
    attestation_sha256 VARCHAR(64) NOT NULL UNIQUE CHECK (LENGTH(attestation_sha256)=64),
    verifier_key_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(verifier_key_sha256)=64),
    signature_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(signature_sha256)=64),
    provider_reference VARCHAR(128) NOT NULL,
    policy_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(policy_sha256)=64),
    verification_evidence_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(verification_evidence_sha256)=64),
    verified_epoch_second BIGINT NOT NULL,
    expires_epoch_second BIGINT NOT NULL,
    CHECK (verified_epoch_second > 0 AND expires_epoch_second > verified_epoch_second
           AND expires_epoch_second - verified_epoch_second <= 86400)
);

CREATE TRIGGER mapping_custody_attestation_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_custody_attestations
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_custody_attestation_no_truncate
BEFORE TRUNCATE ON typed_mapping_custody_attestations
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
