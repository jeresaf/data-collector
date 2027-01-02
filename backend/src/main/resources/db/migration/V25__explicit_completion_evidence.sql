-- Empty immutable completion evidence. No backfill or operational acceptance.
CREATE TABLE typed_mapping_v2_completion_evidence (
    receipt_id UUID PRIMARY KEY,
    request_id UUID NOT NULL UNIQUE,
    recommendation_id UUID NOT NULL UNIQUE,
    grant_id UUID NOT NULL UNIQUE,
    claim_protocol VARCHAR(2) NOT NULL DEFAULT 'V2' CHECK (claim_protocol='V2'),
    attempt_id UUID NOT NULL UNIQUE REFERENCES protected_submission_attempts(attempt_id),
    work_item_id UUID NOT NULL UNIQUE REFERENCES record_work_items(id),
    child_submission_id UUID NOT NULL UNIQUE REFERENCES submissions(id),
    wire_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(wire_sha256)=64),
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (request_id,recommendation_id,grant_id,receipt_id,claim_protocol)
        REFERENCES typed_mapping_consumption_claims(request_id,recommendation_id,grant_id,receipt_id,protocol)
);

CREATE TRIGGER mapping_v2_completion_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_v2_completion_evidence
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_v2_completion_no_truncate
BEFORE TRUNCATE ON typed_mapping_v2_completion_evidence
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
