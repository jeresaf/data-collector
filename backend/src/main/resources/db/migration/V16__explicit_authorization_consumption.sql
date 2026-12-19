-- U06-C2: empty single-use evidence-consumption ledger.
-- No operational grant, consumption writer, delivery API or backfill is installed.
ALTER TABLE typed_mapping_explicit_grant_registry
    ADD CONSTRAINT uq_explicit_consumption_envelope UNIQUE
    (grant_id, recommendation_id, canonical_envelope_sha256, signature_sha256);
ALTER TABLE typed_mapping_verified_consent
    ADD CONSTRAINT uq_explicit_consumption_consent UNIQUE
    (recommendation_id, project_id, work_item_id, intended_actor_id, verification_evidence_sha256);

CREATE TABLE typed_mapping_explicit_consumptions (
    grant_id UUID PRIMARY KEY,
    recommendation_id UUID NOT NULL UNIQUE,
    project_id UUID NOT NULL,
    work_item_id UUID NOT NULL,
    intended_actor_id UUID NOT NULL,
    canonical_envelope_sha256 VARCHAR(64) NOT NULL,
    signature_sha256 VARCHAR(64) NOT NULL,
    verification_evidence_sha256 VARCHAR(64) NOT NULL,
    request_id UUID NOT NULL UNIQUE,
    receipt_id UUID NOT NULL UNIQUE,
    consumed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_explicit_consumption_envelope FOREIGN KEY
        (grant_id, recommendation_id, canonical_envelope_sha256, signature_sha256)
        REFERENCES typed_mapping_explicit_grant_registry
        (grant_id, recommendation_id, canonical_envelope_sha256, signature_sha256),
    CONSTRAINT fk_explicit_consumption_consent FOREIGN KEY
        (recommendation_id, project_id, work_item_id, intended_actor_id, verification_evidence_sha256)
        REFERENCES typed_mapping_verified_consent
        (recommendation_id, project_id, work_item_id, intended_actor_id, verification_evidence_sha256),
    CONSTRAINT ck_explicit_consumption_hash_lengths CHECK
        (LENGTH(canonical_envelope_sha256)=64 AND LENGTH(signature_sha256)=64
         AND LENGTH(verification_evidence_sha256)=64)
);
CREATE INDEX idx_explicit_consumption_project_work
    ON typed_mapping_explicit_consumptions(project_id, work_item_id);

CREATE TRIGGER explicit_consumption_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_explicit_consumptions
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();

CREATE TRIGGER explicit_consumption_no_truncate
BEFORE TRUNCATE ON typed_mapping_explicit_consumptions
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
