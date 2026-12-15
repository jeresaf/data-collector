-- Activation audit structure. The current rehearsal always rolls back all writes.
-- No operational activation, backfill or authority is introduced.
CREATE TABLE typed_mapping_key_activation_audit (
    request_id UUID PRIMARY KEY REFERENCES typed_mapping_custody_attestations(request_id),
    project_id UUID NOT NULL REFERENCES projects(id),
    key_id VARCHAR(64) NOT NULL UNIQUE REFERENCES typed_mapping_trust_keys(key_id),
    predecessor_key_id VARCHAR(64) REFERENCES typed_mapping_trust_keys(key_id),
    witness_user_id UUID NOT NULL REFERENCES users(id),
    activation_kind VARCHAR(32) NOT NULL CHECK (activation_kind IN
        ('NEW_PROJECT_PILOT','ROTATION_REVIEW','COMPROMISE_REPLACEMENT')),
    attestation_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(attestation_sha256)=64),
    activated_epoch_second BIGINT NOT NULL CHECK (activated_epoch_second > 0),
    CHECK ((activation_kind='NEW_PROJECT_PILOT' AND predecessor_key_id IS NULL)
        OR (activation_kind<>'NEW_PROJECT_PILOT' AND predecessor_key_id IS NOT NULL
            AND predecessor_key_id<>key_id))
);

CREATE TRIGGER mapping_key_activation_audit_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_key_activation_audit
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_key_activation_audit_no_truncate
BEFORE TRUNCATE ON typed_mapping_key_activation_audit
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
