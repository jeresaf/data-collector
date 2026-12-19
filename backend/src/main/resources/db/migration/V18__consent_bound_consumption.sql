-- Internal evidence consumption only. No answer delivery or V1 promotion.
CREATE TABLE typed_mapping_consent_bound_consumptions (
    grant_id UUID PRIMARY KEY REFERENCES typed_mapping_consent_bound_registry(grant_id),
    recommendation_id UUID NOT NULL UNIQUE REFERENCES typed_mapping_verified_consent(recommendation_id),
    request_id UUID NOT NULL UNIQUE,
    receipt_id UUID NOT NULL UNIQUE,
    consumed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TRIGGER consent_bound_consumption_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_consent_bound_consumptions
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER consent_bound_consumption_no_truncate
BEFORE TRUNCATE ON typed_mapping_consent_bound_consumptions
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
