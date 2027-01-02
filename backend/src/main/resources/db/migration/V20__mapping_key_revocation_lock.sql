-- Serialize a signing-key revocation INSERT against a V2 consumer's key lock.
-- Existing revocation records are not changed. No authority is enabled.
CREATE FUNCTION lock_typed_mapping_revoked_key() RETURNS trigger AS $$
BEGIN
    PERFORM key_id FROM typed_mapping_trust_keys
        WHERE key_id = NEW.key_id FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Unknown mapping signing key' USING ERRCODE = '23503';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER typed_mapping_key_revocation_lock
BEFORE INSERT ON typed_mapping_key_revocations
FOR EACH ROW EXECUTE FUNCTION lock_typed_mapping_revoked_key();
