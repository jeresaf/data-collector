-- Evidence only: no key activation, no backfill.
CREATE TABLE typed_mapping_custody_challenges (
    nonce VARCHAR(64) PRIMARY KEY CHECK (LENGTH(nonce)=64),
    request_id UUID NOT NULL REFERENCES typed_mapping_key_ceremony_commitments(request_id),
    challenge_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(challenge_sha256)=64),
    issued_epoch_second BIGINT NOT NULL,
    expires_epoch_second BIGINT NOT NULL,
    CHECK (issued_epoch_second > 0 AND expires_epoch_second > issued_epoch_second
           AND expires_epoch_second - issued_epoch_second <= 300),
    UNIQUE (nonce, request_id)
);
CREATE INDEX idx_custody_challenge_request ON typed_mapping_custody_challenges(request_id);
CREATE TABLE typed_mapping_custody_possessions (
    request_id UUID PRIMARY KEY,
    nonce VARCHAR(64) NOT NULL UNIQUE,
    signature_sha256 VARCHAR(64) NOT NULL CHECK (LENGTH(signature_sha256)=64),
    verified_epoch_second BIGINT NOT NULL CHECK (verified_epoch_second > 0),
    FOREIGN KEY (nonce, request_id) REFERENCES typed_mapping_custody_challenges(nonce, request_id)
);

CREATE TRIGGER mapping_custody_challenge_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_custody_challenges
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_custody_challenge_no_truncate
BEFORE TRUNCATE ON typed_mapping_custody_challenges
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_custody_possession_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_custody_possessions
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
CREATE TRIGGER mapping_custody_possession_no_truncate
BEFORE TRUNCATE ON typed_mapping_custody_possessions
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
