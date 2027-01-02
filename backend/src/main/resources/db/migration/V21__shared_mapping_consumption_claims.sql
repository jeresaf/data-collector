-- Shared replay barrier for V1 and V2. Existing conflicting history must
-- fail migration rather than silently discard a consumption record.
CREATE TABLE typed_mapping_consumption_claims (
    request_id UUID PRIMARY KEY,
    recommendation_id UUID NOT NULL UNIQUE,
    grant_id UUID NOT NULL UNIQUE,
    receipt_id UUID NOT NULL UNIQUE,
    protocol VARCHAR(2) NOT NULL CHECK (protocol IN ('V1', 'V2')),
    CONSTRAINT uq_mapping_claim_scope UNIQUE
        (request_id, recommendation_id, grant_id, receipt_id, protocol)
);

INSERT INTO typed_mapping_consumption_claims
    (request_id, recommendation_id, grant_id, receipt_id, protocol)
SELECT request_id, recommendation_id, grant_id, receipt_id, 'V1'
FROM typed_mapping_explicit_consumptions
UNION ALL
SELECT request_id, recommendation_id, grant_id, receipt_id, 'V2'
FROM typed_mapping_consent_bound_consumptions;

ALTER TABLE typed_mapping_explicit_consumptions
    ADD COLUMN claim_protocol VARCHAR(2) NOT NULL DEFAULT 'V1' CHECK (claim_protocol = 'V1');
ALTER TABLE typed_mapping_explicit_consumptions
    ADD CONSTRAINT fk_v1_consumption_claim
    FOREIGN KEY (request_id, recommendation_id, grant_id, receipt_id, claim_protocol)
    REFERENCES typed_mapping_consumption_claims
    (request_id, recommendation_id, grant_id, receipt_id, protocol);

ALTER TABLE typed_mapping_consent_bound_consumptions
    ADD COLUMN claim_protocol VARCHAR(2) NOT NULL DEFAULT 'V2' CHECK (claim_protocol = 'V2');
ALTER TABLE typed_mapping_consent_bound_consumptions
    ADD CONSTRAINT fk_v2_consumption_claim
    FOREIGN KEY (request_id, recommendation_id, grant_id, receipt_id, claim_protocol)
    REFERENCES typed_mapping_consumption_claims
    (request_id, recommendation_id, grant_id, receipt_id, protocol);

CREATE TRIGGER mapping_claim_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_consumption_claims
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_claim_no_truncate
BEFORE TRUNCATE ON typed_mapping_consumption_claims
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
