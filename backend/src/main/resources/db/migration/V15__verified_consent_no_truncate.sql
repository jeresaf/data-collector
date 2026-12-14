-- Ordinary TRUNCATE must not bypass row-level append-only triggers.
CREATE TRIGGER verified_consent_no_truncate
BEFORE TRUNCATE ON typed_mapping_verified_consent
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();

CREATE TRIGGER verified_consent_withdrawal_no_truncate
BEFORE TRUNCATE ON typed_mapping_verified_consent_withdrawals
FOR EACH STATEMENT EXECUTE FUNCTION reject_verified_consent_mutation();
