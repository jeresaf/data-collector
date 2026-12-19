-- Evidence and withdrawal rows are append-only. No operational authority is added.
CREATE FUNCTION reject_verified_consent_mutation() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Verified consent ledger is append-only' USING ERRCODE = '23514';
END;
$$;

CREATE TRIGGER verified_consent_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_verified_consent
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();

CREATE TRIGGER verified_consent_withdrawal_append_only
BEFORE UPDATE OR DELETE ON typed_mapping_verified_consent_withdrawals
FOR EACH ROW EXECUTE FUNCTION reject_verified_consent_mutation();
