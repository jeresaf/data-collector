package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;

import java.security.MessageDigest;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.List;

/**
 * Read-only mobile registry, native schema and reviewer integrity check.
 * Neither version grants operational authority.
 * Never use a positive result as an authorization or consumption decision.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingMobileSignatureEvidenceService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingMobileScopeService mobile;
    private final ExplicitMappingTrustKeyResolver keys;
    private final TypedMappingRecommendationService recommendations;
    private final TypedMappingReviewerEligibilityService reviewers;
    private final NativeTypedMappingInspectionService nativeInspection;
    private final ExplicitMappingMutationLockService mutationLocks;

    public record Evidence(UUID grantId, String state) {
        public boolean canReadHistoricalAnswers() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canSubmit() { return false; }
        public boolean canConsume() { return false; }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Evidence inspect(UUID project, UUID work, ExplicitMappingAuthorizationEnvelope.Envelope envelope) {
        if (envelope == null) return new Evidence(null, "BLOCKED_MISSING_ENVELOPE");
        return inspectEvidence(project, work, envelope.scope(),
                envelope.signatureBase64Url(), null, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Evidence inspectV2(UUID project, UUID work, ExplicitMappingConsentBoundEnvelope.Envelope envelope) {
        if (envelope == null) return new Evidence(null, "BLOCKED_MISSING_ENVELOPE");
        return inspectEvidence(project, work, envelope.scope().mapping(),
                envelope.signatureBase64Url(), envelope.scope().consent(), null);
    }

    /** Fresh committed snapshot only. This is not a delivery or replay authorization. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public Evidence inspectCommittedV2(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt) {
        if (envelope == null) return blocked(null);
        // Authenticate before comparing receipt identifiers so a web caller
        // cannot distinguish a mismatched receipt from a valid mobile scope.
        mobile.inspect(project, work, envelope.scope().mapping());
        if (receipt == null) return blocked(null);
        var identity = envelope.scope().mapping().identity();
        if (!identity.grantId().equals(receipt.grantId()) ||
                !identity.recommendationId().equals(receipt.recommendationId()) ||
                receipt.receiptId() == null || receipt.requestId() == null ||
                new UUID(0, 0).equals(receipt.receiptId()) || new UUID(0, 0).equals(receipt.requestId()))
            return blocked(identity.grantId());
        return inspectEvidence(project, work, envelope.scope().mapping(),
                envelope.signatureBase64Url(), envelope.scope().consent(), receipt);
    }

    /**
     * Recover a previously committed V2 receipt after a lost response.
     * Only the original authenticated mobile scope, exact signed envelope
     * and original request ID can recover it. No new claim or answer access.
     * Call as a standalone request, never while holding a receipt writer's
     * locks. A fresh transaction sees committed state only.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public java.util.Optional<ExplicitMappingConsumptionService.Receipt> recoverCommittedReceiptV2(
            UUID project, UUID work, ExplicitMappingConsentBoundEnvelope.Envelope envelope, UUID requestId) {
        if (envelope == null) return java.util.Optional.empty();
        var scope = envelope.scope().mapping();
        mobile.inspect(project, work, scope);
        if (requestId == null || new UUID(0, 0).equals(requestId)) return java.util.Optional.empty();
        var identity = scope.identity();
        lockRestrictedDeliveryScope(project, work, envelope);
        if (!Boolean.FALSE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM submission_versions WHERE submission_id=?)
                """, Boolean.class, identity.sourceSubmissionId())))
            return java.util.Optional.empty();
        var rows = jdbc.query("""
                SELECT c.receipt_id, c.grant_id, c.recommendation_id, c.request_id
                FROM typed_mapping_consent_bound_consumptions c
                JOIN typed_mapping_consumption_claims x
                  ON x.request_id=c.request_id AND x.recommendation_id=c.recommendation_id
                 AND x.grant_id=c.grant_id AND x.receipt_id=c.receipt_id AND x.protocol='V2'
                JOIN typed_mapping_consent_bound_registry r
                  ON r.grant_id=c.grant_id AND r.recommendation_id=c.recommendation_id
                WHERE c.request_id=? AND r.grant_id=? AND r.recommendation_id=?
                  AND r.project_id=? AND r.work_item_id=? AND r.intended_actor_id=?
                """, (rs, n) -> new ExplicitMappingConsumptionService.Receipt(
                    rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                    rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)),
                requestId, identity.grantId(), identity.recommendationId(),
                project, work, scope.intendedActorId());
        if (rows.size()!=1) return java.util.Optional.empty();
        var receipt = rows.get(0);
        // Self invocation deliberately shares the lock-ordered transaction.
        var proof = inspectCommittedV2(project, work, envelope, receipt);
        return "MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY".equals(proof.state())
                ? java.util.Optional.of(receipt) : java.util.Optional.empty();
    }

    /**
     * Internal lock-ordered delivery rehearsal only. No answer, XML or
     * low-entropy commitment leaves this boundary. The project parent lock
     * serializes application mutations to assignments, schemas and memberships;
     * identity and role rows are locked separately. All evidence is rechecked
     * after lock acquisition and after native projection.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public Evidence rehearseRestrictedV2(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt) {
        if (envelope == null) return blocked(null);
        var scope = envelope.scope().mapping();
        var identity = scope.identity();
        // Preserve the authentication failure boundary: unauthenticated
        // callers must not receive a synthetic evidence-state response.
        mobile.inspect(project, work, scope);
        try {
            lockRestrictedDeliveryScope(project, work, envelope);
            var evidence = rehearseRestrictedV2(project, work, envelope, receipt, null);
            if (!"MOBILE_RESTRICTED_V2_VALUES_VALIDATED_NO_AUTHORITY".equals(evidence.state()))
                return blocked(identity.grantId());
            var current = inspectCommittedV2(project, work, envelope, receipt);
            if (!"MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY".equals(current.state()))
                return blocked(identity.grantId());
            return evidence;
        } catch (Exception rejected) {
            return blocked(identity.grantId());
        }
    }

    // Package-internal shared lock boundary for V2 consumption and use.
    // Both callers must authenticate first and hold a write transaction.
    void lockRestrictedDeliveryScope(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope) {
        var scope = envelope.scope().mapping();
        var identity = scope.identity();
        // The caller authenticates before entering this helper; committed
        // evidence is rechecked under the acquired locks.
        mutationLocks.lockProject(project);
        mutationLocks.lockAmendmentFormAndSource(project, identity.sourceSubmissionId(),
                identity.targetFormVersionId());
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        mutationLocks.lockMobileActor(scope.intendedActorId());
        List<UUID> reviewerIds = List.of(identity.originalReviewerId(), identity.finalSignerId());
        mutationLocks.lockWebUsers(reviewerIds);
        mutationLocks.lockReviewerRoles(project, reviewerIds);
        ExplicitMappingTrustKeyResolver.lockForEvidenceWrite(jdbc, project, identity.signingKeyId());
    }

    // Internal overload: shares the enclosing caller's transaction; no delivery authority.
    private Evidence rehearseRestrictedV2(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt, String expectedDeliveryCommitment) {
        var proof = inspectCommittedV2(project, work, envelope, receipt);
        if (!"MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY".equals(proof.state()))
            return blocked(proof.grantId());
        try {
            var scope = envelope.scope().mapping();
            var identity = scope.identity();
            if (!Boolean.FALSE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM submission_versions WHERE submission_id=?)
                    """, Boolean.class, identity.sourceSubmissionId())))
                return blocked(proof.grantId());
            if (!recommendations.rehearseRestrictedValues(envelope, receipt, nativeInspection, expectedDeliveryCommitment))
                return blocked(proof.grantId());
            Instant now = Instant.now();
            if (now.isBefore(identity.notBefore()) || !now.isBefore(identity.expiresAt()) ||
                    !now.isBefore(scope.consentExpiresAt()) ||
                    !now.isBefore(envelope.scope().consent().expiresAt()))
                return blocked(proof.grantId());
            return new Evidence(proof.grantId(), "MOBILE_RESTRICTED_V2_VALUES_VALIDATED_NO_AUTHORITY");
        } catch (Exception rejected) {
            return blocked(proof.grantId());
        }
    }

    /**
     * Read-only provenance rehearsal for a reserved and content-bound U08
     * amendment. Recompute the wire digest from actual multipart bytes; a
     * receipt or client hash alone is insufficient. No acceptance, delivery,
     * mutation or upload permission is established here.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public Evidence rehearseSubmissionV2(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt, UUID attemptId, String expectedDeliveryCommitment,
            org.springframework.util.MultiValueMap<String, org.springframework.web.multipart.MultipartFile> files) {
        return rehearseSubmissionInTransaction(project,work,envelope,receipt,attemptId,expectedDeliveryCommitment,files);
    }

    // Package-private: callers must share the enclosing write transaction,
    // not suspend it while holding the ordered scope locks.
    Evidence rehearseSubmissionInTransaction(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt, UUID attemptId, String expectedDeliveryCommitment,
            org.springframework.util.MultiValueMap<String, org.springframework.web.multipart.MultipartFile> files) {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive() ||
                org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            throw new IllegalStateException("Write transaction required");
        // Missing commitments must not fall back to the general rehearsal.
        if (expectedDeliveryCommitment == null || !expectedDeliveryCommitment.matches("[0-9a-f]{64}")) {
            if (envelope != null) mobile.inspect(project, work, envelope.scope().mapping());
            return blocked(null);
        }
        if (envelope == null) return blocked(null);
        var scope = envelope.scope().mapping();
        var identity = scope.identity();
        mobile.inspect(project, work, scope);
        try {
            // Shared scope lock also serializes with ordinary amendment intake.
            lockRestrictedDeliveryScope(project, work, envelope);
        } catch (Exception rejected) {
            return blocked(identity.grantId());
        }
        var proof = rehearseRestrictedV2(project, work, envelope, receipt, expectedDeliveryCommitment);
        if (!"MOBILE_RESTRICTED_V2_VALUES_VALIDATED_NO_AUTHORITY".equals(proof.state()))
            return blocked(proof.grantId());
        if (attemptId == null || new UUID(0, 0).equals(attemptId)) return blocked(proof.grantId());
        try {
            var attempts = jdbc.query("""
                    SELECT a.instance_id, a.wire_sha256
                    FROM protected_submission_attempts a
                    JOIN record_work_items w ON w.id=a.work_item_id
                    JOIN submissions src ON src.id=w.source_submission_id
                    WHERE a.attempt_id=? AND a.work_item_id=? AND a.project_id=?
                      AND a.actor_id=? AND a.source_submission_id=? AND a.target_form_version_id=?
                      AND w.project_id=a.project_id AND w.assigned_app_user_id=a.actor_id
                      AND w.source_submission_id=a.source_submission_id
                      AND w.target_form_version_id=a.target_form_version_id
                      AND a.form_id=src.form_id AND w.state='READY' AND w.work_type='AMENDMENT'
                      AND a.wire_sha256 IS NOT NULL AND a.accepted_submission_id IS NULL
                      AND NOT EXISTS (SELECT 1 FROM submission_versions sv
                          WHERE sv.submission_id=src.id)
                    """, (rs,n) -> new Attempt(rs.getString(1), rs.getString(2)),
                    attemptId, work, project, scope.intendedActorId(), identity.sourceSubmissionId(),
                    identity.targetFormVersionId());
            if (attempts.size()!=1) return blocked(proof.grantId());
            var attempt = attempts.get(0);
            if (identity.sourceInstanceId().equals(attempt.instanceId()) ||
                    !attempt.wireHash().matches("[0-9a-f]{64}")) return blocked(proof.grantId());
            var binding = new ProtectedSubmissionCommitment.Binding(project, scope.intendedActorId(),
                    work, identity.sourceSubmissionId(), identity.targetFormVersionId(), attemptId,
                    attempt.instanceId(), RecordWorkService.WorkType.AMENDMENT);
            String wire = ProtectedSubmissionCommitment.fromMultipart(binding, files);
            if (!MessageDigest.isEqual(wire.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                    attempt.wireHash().getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                return blocked(proof.grantId());
            // Current explicit working-copy contract is XML-only. Validate
            // the same bounded bytes again and verify the reserved identity.
            if (files.size() != 1) return blocked(proof.grantId());
            var xmlPart = files.getFirst("xml_submission_file");
            byte[] bytes;
            try (var input = xmlPart.getInputStream()) {
                bytes = input.readNBytes(8_388_609);
            }
            try {
                if (bytes.length == 0 || bytes.length > 8_388_608 ||
                        bytes.length != xmlPart.getSize()) return blocked(proof.grantId());
                // Bind native checking to the exact bytes, including against
                // a mutable MultipartFile implementation.
                // The wire hash was computed above; recompute against the same
                // immutable bytes using the digest-only XML contract below.
                if (!ProtectedSubmissionCommitment.fromXmlOnly(binding, bytes).equals(wire) ||
                        !recommendations.rehearseAmendmentPackage(scope,
                            java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                                .decode(java.nio.ByteBuffer.wrap(bytes)).toString(), attempt.instanceId()))
                    return blocked(proof.grantId());
            } finally {
                java.util.Arrays.fill(bytes, (byte) 0);
            }
            Instant now = Instant.now();
            if (now.isBefore(identity.notBefore()) || !now.isBefore(identity.expiresAt()) ||
                    !now.isBefore(scope.consentExpiresAt()) ||
                    !now.isBefore(envelope.scope().consent().expiresAt()))
                return blocked(proof.grantId());
            var current = inspectCommittedV2(project, work, envelope, receipt);
            if (!"MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY".equals(current.state()))
                return blocked(proof.grantId());
            return new Evidence(proof.grantId(), "MOBILE_V2_BOUND_SUBMISSION_PROVENANCE_ONLY_NO_AUTHORITY");
        } catch (Exception rejected) {
            return blocked(proof.grantId());
        }
    }

    @org.springframework.beans.factory.annotation.Value("${odk.custody.explicit-attempt-rehearsal.enabled:false}")
    private boolean attemptRehearsalEnabled;

    /**
     * Exercise reservation and immutable binding against the actual attempt
     * registry, under the exact committed V2 receipt and ordered scope locks.
     * Disposable synthetic qualification only; no attempt ID is returned,
     * no ordinary-intake veto is relaxed, and all changes roll back.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public Evidence rehearseAttemptReservationV2(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt, UUID clientRequestId,
            String instanceId, String expectedDeliveryCommitment,
            org.springframework.util.MultiValueMap<String, org.springframework.web.multipart.MultipartFile> files) {
        org.springframework.transaction.interceptor.TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        if (!attemptRehearsalEnabled || envelope == null) return blocked(null);
        var scope = envelope.scope().mapping();
        var identity = scope.identity();
        mobile.inspect(project, work, scope);
        if (clientRequestId == null || clientRequestId.equals(new UUID(0,0)) ||
                instanceId == null || instanceId.equals(identity.sourceInstanceId()) ||
                expectedDeliveryCommitment == null || !expectedDeliveryCommitment.matches("[0-9a-f]{64}"))
            return blocked(identity.grantId());
        try {
            lockRestrictedDeliveryScope(project, work, envelope);
            var proof = rehearseRestrictedV2(project, work, envelope, receipt, expectedDeliveryCommitment);
            if (!"MOBILE_RESTRICTED_V2_VALUES_VALIDATED_NO_AUTHORITY".equals(proof.state()))
                return blocked(identity.grantId());
            var forms = jdbc.query("""
                    SELECT s.form_id FROM submissions s JOIN form_versions v ON v.form_id=s.form_id
                    WHERE s.id=? AND v.id=?
                    """,(rs,n)->rs.getObject(1,UUID.class),identity.sourceSubmissionId(),identity.targetFormVersionId());
            if (forms.size()!=1) return blocked(identity.grantId());
            UUID form = forms.get(0);
            if (!Integer.valueOf(0).equals(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM protected_submission_attempts
                    WHERE work_item_id=? OR (form_id=? AND instance_id=?)
                    """,Integer.class,work,form,instanceId)) ||
                    !Integer.valueOf(0).equals(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM submissions WHERE form_id=? AND instance_id=?
                    """,Integer.class,form,instanceId))) return blocked(identity.grantId());
            UUID attempt = UUID.randomUUID();
            var binding = new ProtectedSubmissionCommitment.Binding(project,scope.intendedActorId(),work,
                    identity.sourceSubmissionId(),identity.targetFormVersionId(),attempt,instanceId,
                    RecordWorkService.WorkType.AMENDMENT);
            String wire = ProtectedSubmissionCommitment.fromMultipart(binding,files);
            if (jdbc.update("""
                    INSERT INTO protected_submission_attempts
                    (work_item_id,attempt_id,client_request_id,project_id,actor_id,
                     source_submission_id,target_form_version_id,form_id,instance_id)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """,work,attempt,clientRequestId,project,scope.intendedActorId(),
                    identity.sourceSubmissionId(),identity.targetFormVersionId(),form,instanceId)!=1)
                return blocked(identity.grantId());
            if (jdbc.update("""
                    UPDATE protected_submission_attempts SET wire_sha256=?
                    WHERE work_item_id=? AND attempt_id=? AND wire_sha256 IS NULL
                      AND accepted_submission_id IS NULL
                    """,wire,work,attempt)!=1) return blocked(identity.grantId());
            // Self invocation shares this transaction, including the temporary
            // reservation; the provenance gate independently rehashes actual bytes.
            var bound = rehearseSubmissionV2(project,work,envelope,receipt,attempt,expectedDeliveryCommitment,files);
            if (!"MOBILE_V2_BOUND_SUBMISSION_PROVENANCE_ONLY_NO_AUTHORITY".equals(bound.state()))
                return blocked(identity.grantId());
            return new Evidence(identity.grantId(),"MOBILE_V2_ATTEMPT_RESERVATION_REHEARSED_ROLLBACK_ONLY");
        } catch (Exception rejected) {
            return blocked(identity.grantId());
        }
    }

    private record Attempt(String instanceId, String wireHash) { }

    private Evidence inspectEvidence(UUID project, UUID work,
            ExplicitMappingAuthorizationEnvelope.Scope scope, String signatureBase64Url,
            ExplicitMappingConsentBoundEnvelope.ConsentBinding binding,
            ExplicitMappingConsumptionService.Receipt receipt) {
        var identity = scope.identity();
        mobile.inspect(project, work, scope);
        UUID grant = identity.grantId();
        Instant now = Instant.now();
        var key = keys.resolve(project, identity.signingKeyId(), now);
        if (key.isEmpty() || identity.issuedAt().isBefore(key.get().validFrom()) ||
                identity.expiresAt().isAfter(key.get().validUntil()) ||
                now.isBefore(identity.notBefore()) || !now.isBefore(identity.expiresAt()) ||
                !now.isBefore(scope.consentExpiresAt())) return blocked(grant);
        try {
            if (receipt != null) {
                Integer committed = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM typed_mapping_consent_bound_consumptions c
                        JOIN typed_mapping_consumption_claims x
                          ON x.request_id=c.request_id AND x.recommendation_id=c.recommendation_id
                         AND x.grant_id=c.grant_id AND x.receipt_id=c.receipt_id
                         AND x.protocol=c.claim_protocol
                        WHERE c.grant_id=? AND c.recommendation_id=? AND c.receipt_id=?
                          AND c.request_id=? AND x.protocol='V2'
                        """, Integer.class, grant, identity.recommendationId(),
                        receipt.receiptId(), receipt.requestId());
                if (committed == null || committed != 1) return blocked(grant);
            }
            if (!recommendations.matchesLiveFingerprints(identity) ||
                    !reviewers.recordedReviewersEligible(identity) ||
                    !recommendations.matchesRecordedProposal(scope)) return blocked(grant);
            byte[] canonical = binding == null ? ExplicitMappingAuthorizationEnvelope.canonicalBytes(scope) :
                    ExplicitMappingConsentBoundEnvelope.canonicalBytes(
                            new ExplicitMappingConsentBoundEnvelope.Scope(scope, binding));
            byte[] signature = Base64.getUrlDecoder().decode(signatureBase64Url);
            var verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key.get().publicKey());
            verifier.update(canonical);
            if (!verifier.verify(signature)) return blocked(grant);
            // The registry name is selected exclusively by the internal protocol version.
            String registry = binding == null ? "typed_mapping_explicit_grant_registry" :
                    "typed_mapping_consent_bound_registry";
            Integer matches = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM %s r
                    JOIN typed_mapping_explicit_endorsements e ON e.recommendation_id=r.recommendation_id
                    JOIN typed_mapping_consent_evidence c ON c.recommendation_id=r.recommendation_id
                    JOIN typed_mapping_verified_consent v ON v.recommendation_id=r.recommendation_id
                    WHERE r.grant_id=? AND r.recommendation_id=? AND r.signing_key_id=?
                      AND r.canonical_envelope_sha256=? AND r.signature_sha256=?
                      AND e.reviewer_id=? AND e.signer_id=? AND e.recommendation_sha256=?
                      AND e.manifest_sha256=? AND e.evidence_sha256=?
                      AND c.endorsement_sha256=e.evidence_sha256 AND c.manifest_sha256=e.manifest_sha256
                      AND c.attestor_id=e.signer_id AND c.evidence_sha256=? AND c.expires_epoch_second=?
                      AND v.project_id=? AND v.work_item_id=? AND v.intended_actor_id=?
                      AND v.source_submission_id=? AND v.target_form_version_id=?
                      AND v.manifest_sha256=e.manifest_sha256 AND v.attestation_sha256=c.evidence_sha256
                      AND v.verified_epoch_second<=? AND v.expires_epoch_second>?
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_grant_revocations x WHERE x.grant_id=r.grant_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_key_revocations x WHERE x.key_id=r.signing_key_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_final_denials x WHERE x.recommendation_id=r.recommendation_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_verified_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                      AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_consumptions x WHERE x.recommendation_id=r.recommendation_id)
                      %s
                    """.formatted(registry, receipt == null ?
                            "AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_bound_consumptions x WHERE x.recommendation_id=r.recommendation_id)" :
                            "AND EXISTS (SELECT 1 FROM typed_mapping_consent_bound_consumptions x WHERE x.recommendation_id=r.recommendation_id AND x.grant_id=r.grant_id)"), Integer.class, grant, identity.recommendationId(), identity.signingKeyId(),
                    hash(canonical), hash(signature), identity.originalReviewerId(), identity.finalSignerId(),
                    identity.recommendationEvidenceSha256(), scope.manifest().sha256(), scope.endorsementSha256(),
                    scope.consentEvidenceSha256(), scope.consentExpiresAt().getEpochSecond(),
                    project, work, scope.intendedActorId(), identity.sourceSubmissionId(),
                    identity.targetFormVersionId(), now.getEpochSecond(), now.getEpochSecond());
            if (matches == null || matches != 1) return blocked(grant);
            if (binding != null) {
                Integer bound = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM typed_mapping_consent_bound_registry r
                        JOIN typed_mapping_verified_consent v ON v.recommendation_id=r.recommendation_id
                        WHERE r.grant_id=? AND r.project_id=? AND r.work_item_id=? AND r.intended_actor_id=?
                          AND r.verification_evidence_sha256=v.verification_evidence_sha256
                          AND v.subject_reference_sha256=? AND v.verification_evidence_sha256=?
                          AND v.verifier_reference=? AND v.verified_epoch_second=? AND v.expires_epoch_second=?
                        """, Integer.class, grant, project, work, scope.intendedActorId(),
                        binding.subjectReferenceSha256(), binding.verificationEvidenceSha256(),
                        binding.verifierReference(), binding.verifiedAt().getEpochSecond(),
                        binding.expiresAt().getEpochSecond());
                if (bound == null || bound != 1 ||
                        now.isBefore(binding.verifiedAt()) || !now.isBefore(binding.expiresAt())) return blocked(grant);
            }
            // Recompute persisted evidence instead of relying on matching
            // stored fingerprints alone. Domain encodings match the issuer.
            var attestations = jdbc.query("""
                    SELECT external_evidence_sha256, attestor_id, expires_epoch_second
                    FROM typed_mapping_consent_evidence WHERE recommendation_id=?
                    """, (rs, n) -> new Attestation(rs.getString(1),
                    rs.getObject(2, UUID.class), rs.getLong(3)), identity.recommendationId());
            if (attestations.size() != 1) return blocked(grant);
            var attestation = attestations.get(0);
            if (attestation.externalHash() == null ||
                    !attestation.externalHash().matches("[0-9a-f]{64}")) return blocked(grant);
            String endorsement = hash(String.join("\n", "DC_EXPLICIT_ENDORSEMENT_V1",
                    project.toString(), work.toString(), identity.recommendationId().toString(),
                    identity.originalReviewerId().toString(), identity.finalSignerId().toString(),
                    identity.recommendationEvidenceSha256(), scope.manifest().sha256())
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            String consent = ExplicitMappingConsentEvidenceService.digest(project, work,
                    identity.recommendationId(), attestation.attestor(), endorsement,
                    scope.manifest().sha256(), attestation.externalHash(), attestation.expiry());
            if (!endorsement.equals(scope.endorsementSha256()) ||
                    !consent.equals(scope.consentEvidenceSha256())) return blocked(grant);

            if (!nativeInspection.matchesLiveNativeRules(scope)) return blocked(grant);
            Instant after = Instant.now();
            if (after.isBefore(identity.notBefore()) || !after.isBefore(identity.expiresAt()) ||
                    !after.isBefore(scope.consentExpiresAt()) || !after.isBefore(key.get().validUntil()) ||
                    (binding != null && !after.isBefore(binding.expiresAt()))) return blocked(grant);
            if (receipt != null) return new Evidence(grant, "MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY");
            return new Evidence(grant, binding == null ? "MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY" :
                    "MOBILE_REGISTERED_V2_EVIDENCE_ONLY_NO_AUTHORITY");
        } catch (Exception failure) {
            return blocked(grant);
        }
    }

    private record Attestation(String externalHash, UUID attestor, long expiry) { }

    private static Evidence blocked(UUID grant) {
        return new Evidence(grant, "BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY");
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
