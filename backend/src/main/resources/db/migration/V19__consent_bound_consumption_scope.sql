-- Bind the consumed recommendation to the exact registered V2 grant.
ALTER TABLE typed_mapping_consent_bound_registry
    ADD CONSTRAINT uq_v2_consumption_scope UNIQUE (grant_id, recommendation_id);
ALTER TABLE typed_mapping_consent_bound_consumptions
    ADD CONSTRAINT fk_v2_consumption_scope FOREIGN KEY (grant_id, recommendation_id)
    REFERENCES typed_mapping_consent_bound_registry(grant_id, recommendation_id);
