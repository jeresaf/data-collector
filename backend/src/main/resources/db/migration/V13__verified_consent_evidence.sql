-- U06-C1: independent consent verification evidence, not operational authority.
-- Starts empty; existing external attestations are never promoted.
CREATE TABLE typed_mapping_verified_consent (
    recommendation_id UUID PRIMARY KEY REFERENCES typed_mapping_consent_evidence(recommendation_id),
    project_id UUID NOT NULL REFERENCES projects(id),
    work_item_id UUID NOT NULL REFERENCES record_work_items(id),
    source_submission_id UUID NOT NULL REFERENCES submissions(id),
    target_form_version_id UUID NOT NULL REFERENCES form_versions(id),
    intended_actor_id UUID NOT NULL REFERENCES app_users(id),
    manifest_sha256 VARCHAR(64) NOT NULL,
    attestation_sha256 VARCHAR(64) NOT NULL,
    subject_reference_sha256 VARCHAR(64) NOT NULL,
    verification_evidence_sha256 VARCHAR(64) NOT NULL,
    verifier_reference VARCHAR(128) NOT NULL,
    verified_epoch_second BIGINT NOT NULL,
    expires_epoch_second BIGINT NOT NULL,
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_verified_consent_time CHECK (expires_epoch_second > verified_epoch_second),
    CONSTRAINT ck_verified_consent_independent CHECK (verification_evidence_sha256 <> attestation_sha256),
    CONSTRAINT ck_verified_consent_hash_lengths CHECK (
        LENGTH(manifest_sha256)=64 AND LENGTH(attestation_sha256)=64
        AND LENGTH(subject_reference_sha256)=64 AND LENGTH(verification_evidence_sha256)=64),
    CONSTRAINT uq_verified_consent_evidence UNIQUE (recommendation_id, verification_evidence_sha256)
);
CREATE TABLE typed_mapping_verified_consent_withdrawals (
    recommendation_id UUID PRIMARY KEY,
    verification_evidence_sha256 VARCHAR(64) NOT NULL,
    recorded_by UUID NOT NULL REFERENCES users(id),
    reason VARCHAR(32) NOT NULL CHECK (reason IN ('CONSENT_WITHDRAWN','EVIDENCE_INVALID','SECURITY')),
    recorded_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_verified_consent_withdrawal FOREIGN KEY (recommendation_id, verification_evidence_sha256)
        REFERENCES typed_mapping_verified_consent(recommendation_id, verification_evidence_sha256)
);
CREATE INDEX idx_verified_consent_project_work ON typed_mapping_verified_consent(project_id, work_item_id);
