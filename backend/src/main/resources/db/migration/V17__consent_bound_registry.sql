-- Empty evidence-only registry; no V1 promotion or answer delivery.
CREATE TABLE typed_mapping_consent_bound_registry (
    grant_id UUID PRIMARY KEY,
    recommendation_id UUID NOT NULL UNIQUE,
    project_id UUID NOT NULL,
    work_item_id UUID NOT NULL,
    intended_actor_id UUID NOT NULL,
    signing_key_id VARCHAR(64) NOT NULL REFERENCES typed_mapping_trust_keys(key_id),
    verification_evidence_sha256 VARCHAR(64) NOT NULL,
    canonical_envelope_sha256 VARCHAR(64) NOT NULL,
    signature_sha256 VARCHAR(64) NOT NULL,
    registered_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_v2_verified_consent FOREIGN KEY
        (recommendation_id, project_id, work_item_id, intended_actor_id, verification_evidence_sha256)
        REFERENCES typed_mapping_verified_consent
        (recommendation_id, project_id, work_item_id, intended_actor_id, verification_evidence_sha256),
    CONSTRAINT ck_v2_hash_lengths CHECK
        (LENGTH(verification_evidence_sha256)=64 AND LENGTH(canonical_envelope_sha256)=64
         AND LENGTH(signature_sha256)=64)
);

CREATE TRIGGER consent_bound_registry_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_consent_bound_registry
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER consent_bound_registry_no_truncate
BEFORE TRUNCATE ON typed_mapping_consent_bound_registry
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
