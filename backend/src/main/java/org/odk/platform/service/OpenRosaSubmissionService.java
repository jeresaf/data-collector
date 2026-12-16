package org.odk.platform.service;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.odk.platform.audit.AuditActions;
import org.odk.platform.audit.AuditService;
import org.odk.platform.domain.AppUser;
import org.odk.platform.domain.FormVersion;
import org.odk.platform.domain.Project;
import org.odk.platform.domain.Submission;
import org.odk.platform.domain.XForm;
import org.odk.platform.repository.AppUserProjectRepository;
import org.odk.platform.repository.FormVersionRepository;
import org.odk.platform.repository.ProjectRepository;
import org.odk.platform.repository.SubmissionRepository;
import org.odk.platform.repository.XFormRepository;
import org.odk.platform.security.CurrentUserService;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Single transactional intake path for project-scoped and compatibility
 * OpenRosa submission endpoints.
 */
@Service
@RequiredArgsConstructor
public class OpenRosaSubmissionService {

    private final ProjectRepository projectRepository;
    private final XFormRepository xFormRepository;
    private final FormVersionRepository formVersionRepository;
    private final SubmissionRepository submissionRepository;
    private final AppUserProjectRepository appUserProjectRepository;
    private final CurrentUserService currentUserService;
    private final FormExternalDatasetService externalDatasetService;
    private final EntityListDatasetService entityListDatasetService;
    private final SubmissionXmlParser xmlParser;
    private final SubmissionProcessingService processingService;
    private final SubmissionPersistenceService persistenceService;
    private final SubmissionAttachmentService attachmentService;
    private final SubmissionReplacementService replacementService;
    private final RecordWorkService recordWorkService;
    private final AuditService auditService;
    private final ExplicitMappingMobileSignatureEvidenceService explicitEvidence;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Value("${odk.custody.explicit-acceptance-rehearsal.enabled:false}")
    private boolean explicitAcceptanceRehearsalEnabled;

    @Transactional
    public Receipt receive(
            UUID projectId,
            MultipartFile submissionFile,
            MultiValueMap<String, MultipartFile> multipartFiles,
            HttpServletRequest request) {

        Project project = projectRepository.findById(projectId)
                .filter(Project::getIsActive)
                .orElseThrow(() -> new IntakeException(HttpStatus.NOT_FOUND, "Project not found"));

        if (submissionFile == null || submissionFile.isEmpty()) {
            throw new IntakeException(HttpStatus.BAD_REQUEST, "Missing xml_submission_file");
        }

        final String xmlContent;
        try {
            xmlContent = new String(submissionFile.getBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IntakeException(HttpStatus.BAD_REQUEST, "Could not read submission XML", e);
        }

        final SubmissionXmlParser.SubmissionEnvelope envelope;
        try {
            envelope = xmlParser.parseEnvelope(xmlContent);
        } catch (IllegalArgumentException e) {
            throw new IntakeException(HttpStatus.BAD_REQUEST, e.getMessage(), e);
        }

        XForm form = xFormRepository.findByXmlnsAndProjectId(envelope.formId(), projectId)
                .filter(candidate -> Boolean.TRUE.equals(candidate.getIsPublished()))
                .filter(candidate -> Boolean.TRUE.equals(candidate.getIsActive()))
                .orElseThrow(() -> new IntakeException(
                        HttpStatus.NOT_FOUND, "Form not found or not published"));

        AppUser appUser = currentAppUser().orElse(null);
        if (appUser != null) {
            List<UUID> assignedFormIds = appUserProjectRepository
                    .findAssignedFormIdsByAppUserIdAndProjectId(appUser.getId(), projectId);
            if (!assignedFormIds.contains(form.getId())) {
                throw new IntakeException(
                        HttpStatus.FORBIDDEN, "App user is not assigned to this form");
            }
        }

        FormVersion formVersion = resolveFormVersion(form, envelope.version());
        if (formVersion.getXmlContent() == null || formVersion.getXmlContent().isBlank()) {
            throw new IntakeException(HttpStatus.NOT_FOUND, "Published form version has no XML");
        }

        String instanceId = envelope.instanceId();
        if (instanceId == null || instanceId.isBlank()) {
            instanceId = "uuid:" + UUID.randomUUID();
        }

        // Serialize reservation and intake for this form, including legacy
        // OpenRosa uploads. The lock is retained through the intake commit.
        recordWorkService.lockSubmissionForm(form.getId());
        Optional<Submission> duplicate = submissionRepository
                .findByFormIdAndInstanceId(form.getId(), instanceId);
        if (duplicate.isPresent()) {
            String attemptHeader = request.getHeader("X-DataCollector-Attempt-Id");
            if (attemptHeader != null) {
                try {
                    recordWorkService.verifyProtectedReplay(projectId, appUser, formVersion,
                            instanceId, envelope.deprecatedId() != null,
                            request.getHeader("X-DataCollector-Work-Item-Id"), attemptHeader,
                            duplicate.get().getId(), multipartFiles);
                    return new Receipt(duplicate.get(), instanceId, envelope.deprecatedId() != null, detectSourceClient(request));
                } catch (ResponseStatusException ex) {
                    throw intakeFailure(ex, "Protected replay denied");
                }
            }
            Map<String, Object> details = auditDetails(
                    projectId, form, formVersion, instanceId, request);
            auditService.log(
                    AuditActions.SUBMISSION_DUPLICATE,
                    "SUBMISSION",
                    duplicate.get().getId(),
                    instanceId,
                    details);
            throw new IntakeException(HttpStatus.CONFLICT, "Duplicate submission instanceID");
        }

        Submission original = null;
        if (envelope.deprecatedId() != null) {
            original = submissionRepository
                    .findByFormIdAndInstanceId(form.getId(), envelope.deprecatedId())
                    .orElseThrow(() -> new IntakeException(
                            HttpStatus.NOT_FOUND, "Deprecated submission not found"));

            // A form assignment permits submitting a NEW observation; it does
            // not permit amending another enumerator's existing record. The
            // deprecatedID route is also available without a work-item header,
            // so work ownership checks alone do not protect this legacy path.
            //
            // A historical record with no App User owner cannot be reassigned
            // implicitly. An explicit, audited delegation flow must be designed
            // separately before supporting edits to such records.
            if (appUser == null
                    || original.getSubmittedBy() == null
                    || !appUser.getId().equals(original.getSubmittedBy().getId())) {
                // Do not reveal whether an enumerated instanceID belongs to a
                // different owner or has no known owner.
                throw new IntakeException(
                        HttpStatus.NOT_FOUND, "Deprecated submission not found");
            }
        }

        SubmissionXmlParser.ValidatedSubmission validated = validateSubmission(formVersion, xmlContent);

        SubmissionProcessingService.ProcessedSubmission processed =
                processingService.processValidatedSubmission(
                        validated.jsonContent(),
                        xmlContent,
                        formVersion,
                        appUser,
                        instanceId);

        String sourceClient = detectSourceClient(request);
        Map<String, Object> initialMetadata = requestMetadata(request, sourceClient);

        Submission submission = Submission.builder()
                .instanceId(instanceId)
                .xmlContent(xmlContent)
                .form(form)
                .formVersion(formVersion)
                .submittedBy(appUser)
                .submittedAt(Instant.now())
                .status("SUBMITTED")
                .metadata(initialMetadata)
                .build();

        boolean replacement = original != null;
        if (replacement) {
            // Serializes concurrent edits against the same source. The
            // server-owned work item carries its original creation-time
            // watermark, so an offline AMENDMENT cannot overwrite changes
            // made while the phone was disconnected. No new files, archive
            // rows or replacement submissions have been written yet.
            replacementService.lockOriginalForReplacement(original);
            try {
                recordWorkService.requireFreshAmendmentWork(
                        projectId, appUser, original, formVersion,
                        request.getHeader("X-DataCollector-Work-Item-Id"));
            } catch (ResponseStatusException ex) {
                throw intakeFailure(ex, "Stale amendment work");
            }
        }
        UUID protectedAttempt;
        try {
            protectedAttempt = recordWorkService.admitProtectedAttempt(projectId, appUser, formVersion,
                    instanceId, replacement, request.getHeader("X-DataCollector-Work-Item-Id"),
                    request.getHeader("X-DataCollector-Attempt-Id"), multipartFiles);
        } catch (ResponseStatusException ex) {
            throw intakeFailure(ex, "Protected submission denied");
        }
        Submission saved = replacement
                ? replacementService.createReplacement(original, submission, envelope.deprecatedId())
                : submissionRepository.saveAndFlush(submission);

        Map<String, Object> eventDetails = auditDetails(
                projectId, form, formVersion, instanceId, request);
        if (replacement) {
            eventDetails.put("deprecatedId", envelope.deprecatedId());
            eventDetails.put("replacesSubmissionId", original.getId().toString());
        }

        saved = persistenceService.persistProcessedData(
                saved,
                processed,
                validated.formDef(),
                sourceClient,
                replacement ? "REPLACED" : "RECEIVED",
                appUser == null ? null : "APP_USER",
                appUser == null ? null : appUser.getId(),
                eventDetails);

        storeAttachments(saved, multipartFiles, xmlContent);

        // An explicit server-owned work ID links a NEW follow-up observation to
        // its source, or records an amendment against a newer form version.
        // The entire intake transaction rolls back if the work ID/permission or
        // source/target semantics are invalid. Legacy OpenRosa submissions remain
        // supported when this optional header is absent.
        try {
            recordWorkService.completeIfPresent(projectId, appUser, original, saved,
                    formVersion, request.getHeader("X-DataCollector-Work-Item-Id"));
            if (protectedAttempt != null) recordWorkService.acceptProtectedAttempt(protectedAttempt, saved.getId());
        } catch (ResponseStatusException ex) {
            throw intakeFailure(ex, "Invalid work item");
        }

        auditService.log(
                replacement ? AuditActions.SUBMISSION_REPLACED : AuditActions.SUBMISSION_RECEIVED,
                "SUBMISSION",
                saved.getId(),
                instanceId,
                eventDetails);

        return new Receipt(saved, instanceId, replacement, sourceClient);
    }

    /**
     * Internal synthetic-only acceptance and acknowledgement rehearsal. Never
     * called by receive() or a controller. No bypass flag is added to ordinary
     * OpenRosa admission. All persistence uses the existing replacement,
     * normalization, work-link and protected-completion services in one
     * transaction marked rollback-only before any work. XML-only; the
     * external/async audit dispatcher and attachment storage are not invoked.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED,
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW,
            rollbackFor = Exception.class)
    public ExplicitMappingMobileSignatureEvidenceService.Evidence rehearseExplicitAcceptanceV2(
            UUID projectId, UUID workId, ExplicitMappingConsentBoundEnvelope.Envelope signed,
            ExplicitMappingConsumptionService.Receipt receipt, UUID attemptId,
            String expectedDeliveryCommitment, MultiValueMap<String, MultipartFile> parts) throws IOException {
        org.springframework.transaction.interceptor.TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
        var evidence = exerciseExplicitAcceptanceInTransaction(projectId,workId,signed,receipt,attemptId,
                expectedDeliveryCommitment,parts);
        return "MOBILE_V2_AMENDMENT_PERSISTENCE_VERIFIED_NO_AUTHORITY".equals(evidence.state())
                ? new ExplicitMappingMobileSignatureEvidenceService.Evidence(evidence.grantId(),
                    "MOBILE_V2_AMENDMENT_ACCEPTANCE_REHEARSED_ROLLBACK_ONLY") : evidence;
    }

    // Private persistence core. The only production-source caller always
    // marks its transaction rollback-only. No commit switch or public
    // committing entry point exists. Disposable tests exercise this core
    // inside their own isolated transaction using test-only reflection.
    private ExplicitMappingMobileSignatureEvidenceService.Evidence exerciseExplicitAcceptanceInTransaction(
            UUID projectId, UUID workId, ExplicitMappingConsentBoundEnvelope.Envelope signed,
            ExplicitMappingConsumptionService.Receipt receipt, UUID attemptId,
            String expectedDeliveryCommitment, MultiValueMap<String, MultipartFile> parts) throws IOException {
        if (!org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive() ||
                org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly() ||
                !explicitAcceptanceRehearsalEnabled || signed == null)
            throw new IllegalStateException("Explicit acceptance rehearsal unavailable");
        var scope = signed.scope().mapping();
        var identity = scope.identity();
        var proof = explicitEvidence.rehearseSubmissionInTransaction(projectId,workId,signed,receipt,
                attemptId,expectedDeliveryCommitment,parts);
        if (!"MOBILE_V2_BOUND_SUBMISSION_PROVENANCE_ONLY_NO_AUTHORITY".equals(proof.state()))
            return proof;

        // The exact receipt, actor, project/form/source/work and key locks
        // remain held. Pin the immutable XML bytes again before persistence.
        var attempts = jdbc.query("""
                SELECT instance_id,wire_sha256 FROM protected_submission_attempts
                WHERE attempt_id=? AND work_item_id=? AND project_id=? AND actor_id=?
                  AND source_submission_id=? AND target_form_version_id=?
                  AND accepted_submission_id IS NULL
                """,(rs,n)->new BoundPackage(rs.getString(1),rs.getString(2)),
                attemptId,workId,projectId,scope.intendedActorId(),
                identity.sourceSubmissionId(),identity.targetFormVersionId());
        if (attempts.size()!=1 || parts==null || parts.size()!=1 ||
                parts.get("xml_submission_file")==null || parts.get("xml_submission_file").size()!=1)
            throw new IllegalStateException("Explicit acceptance rehearsal unavailable");
        var attempt = attempts.get(0);
        byte[] bytes;
        var part = parts.getFirst("xml_submission_file");
        try (var input = part.getInputStream()) {
            bytes = input.readNBytes(8_388_609);
        }
        try {
            if (bytes.length==0 || bytes.length>8_388_608 || bytes.length!=part.getSize())
                throw new IllegalStateException("Explicit acceptance rehearsal unavailable");
            var binding = new ProtectedSubmissionCommitment.Binding(projectId,scope.intendedActorId(),workId,
                    identity.sourceSubmissionId(),identity.targetFormVersionId(),attemptId,attempt.instanceId(),
                    RecordWorkService.WorkType.AMENDMENT);
            if (!ProtectedSubmissionCommitment.fromXmlOnly(binding,bytes).equals(attempt.wireHash()))
                throw new IllegalStateException("Explicit acceptance rehearsal unavailable");
            String xml = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            var envelope = xmlParser.parseEnvelope(xml);
            AppUser actor = currentAppUser().orElseThrow();
            Submission original = submissionRepository.findById(identity.sourceSubmissionId()).orElseThrow();
            FormVersion target = formVersionRepository.findByIdWithFormFetch(identity.targetFormVersionId()).orElseThrow();
            XForm form = target.getForm();
            if (!scope.intendedActorId().equals(actor.getId()) || original.getSubmittedBy()==null ||
                    !actor.getId().equals(original.getSubmittedBy().getId()) ||
                    !projectId.equals(form.getProject().getId()) ||
                    !form.getId().equals(original.getForm().getId()) ||
                    !identity.sourceInstanceId().equals(original.getInstanceId()) ||
                    !identity.sourceInstanceId().equals(envelope.deprecatedId()) ||
                    !attempt.instanceId().equals(envelope.instanceId()) ||
                    !form.getXmlns().equals(envelope.formId()) ||
                    !target.getVersion().equals(envelope.version()) ||
                    submissionRepository.findByFormIdAndInstanceId(form.getId(),attempt.instanceId()).isPresent())
                throw new IllegalStateException("Explicit acceptance rehearsal unavailable");

            String originalXml = original.getXmlContent();
            var validated = validateSubmission(target,xml);
            var processed = processingService.processValidatedSubmission(validated.jsonContent(),xml,
                    target,actor,attempt.instanceId());
            Instant now = Instant.now();
            if (now.isBefore(identity.notBefore()) || !now.isBefore(identity.expiresAt()) ||
                    !now.isBefore(scope.consentExpiresAt()) || !now.isBefore(signed.scope().consent().expiresAt()))
                throw new IllegalStateException("Explicit acceptance rehearsal unavailable");
            Submission child = Submission.builder().instanceId(attempt.instanceId()).xmlContent(xml)
                    .form(form).formVersion(target).submittedBy(actor).submittedAt(now)
                    .status("SUBMITTED").metadata(new LinkedHashMap<>()).build();
            Submission saved = replacementService.createReplacement(original,child,identity.sourceInstanceId());
            saved = persistenceService.persistProcessedData(saved,processed,validated.formDef(),
                    "Explicit amendment rehearsal","REPLACED","APP_USER",actor.getId(),
                    Map.of("rehearsal",true,"replacesSubmissionId",original.getId().toString()));
            recordWorkService.completeIfPresent(projectId,actor,original,saved,target,workId.toString());
            recordWorkService.acceptProtectedAttempt(attemptId,saved.getId());
            var completion = recordWorkService.protectedAttemptStatus(projectId,workId,attemptId);
            if (completion.state()!=RecordWorkService.AttemptState.COMPLETED_VERIFIED ||
                    !saved.getId().equals(completion.completion().submissionId()) ||
                    !java.util.Objects.equals(originalXml,jdbc.queryForObject(
                        "SELECT xml_content FROM submissions WHERE id=?",String.class,original.getId())))
                throw new IllegalStateException("Explicit acceptance rehearsal unavailable");
            if (jdbc.update("""
                    INSERT INTO typed_mapping_v2_completion_evidence
                    (receipt_id,request_id,recommendation_id,grant_id,attempt_id,work_item_id,
                     child_submission_id,wire_sha256)
                    VALUES (?,?,?,?,?,?,?,?)
                    """,receipt.receiptId(),receipt.requestId(),receipt.recommendationId(),
                    receipt.grantId(),attemptId,workId,saved.getId(),attempt.wireHash())!=1)
                throw new IllegalStateException("Explicit completion evidence unavailable");
            var recovered = recoverExplicitCompletionInTransaction(projectId,workId,signed,receipt,attemptId);
            if (!"MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY".equals(recovered.state()) ||
                    recovered.canSubmit() || recovered.canReadHistoricalAnswers())
                throw new IllegalStateException("Explicit completion evidence unavailable");
            // A fabricated receipt must not recover the temporary completion.
            var wrongReceipt = new ExplicitMappingConsumptionService.Receipt(UUID.randomUUID(),
                    receipt.grantId(),receipt.recommendationId(),receipt.requestId());
            if (!"BLOCKED_EXPLICIT_COMPLETION_EVIDENCE".equals(
                    recoverExplicitCompletionInTransaction(projectId,workId,signed,wrongReceipt,attemptId).state()))
                throw new IllegalStateException("Explicit completion evidence unavailable");
            // Exercise exact replay acknowledgement against the persisted
            // temporary child and immutable link; never execute a second write.
            recordWorkService.verifyProtectedReplay(projectId,actor,target,attempt.instanceId(),true,
                    workId.toString(),attemptId.toString(),saved.getId(),parts);
            return new ExplicitMappingMobileSignatureEvidenceService.Evidence(identity.grantId(),
                    "MOBILE_V2_AMENDMENT_PERSISTENCE_VERIFIED_NO_AUTHORITY");
        } finally {
            java.util.Arrays.fill(bytes,(byte)0);
        }
    }

    /**
     * Standalone fresh-snapshot recovery of completed evidence, not a fresh
     * grant or resend authorization. Completion records historical acceptance;
     * it must not require READY work or a still-unexpired original grant.
     * No HTTP route, answer, child identifier or wire hash is returned.
     */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED,
            propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public ExplicitMappingMobileSignatureEvidenceService.Evidence recoverExplicitCompletionV2(
            UUID projectId, UUID workId, ExplicitMappingConsentBoundEnvelope.Envelope signed,
            ExplicitMappingConsumptionService.Receipt receipt, UUID attemptId) {
        return recoverExplicitCompletionInTransaction(projectId,workId,signed,receipt,attemptId);
    }

    private ExplicitMappingMobileSignatureEvidenceService.Evidence recoverExplicitCompletionInTransaction(
            UUID projectId, UUID workId, ExplicitMappingConsentBoundEnvelope.Envelope signed,
            ExplicitMappingConsumptionService.Receipt receipt, UUID attemptId) {
        var blocked = new ExplicitMappingMobileSignatureEvidenceService.Evidence(null,
                "BLOCKED_EXPLICIT_COMPLETION_EVIDENCE");
        if (!explicitAcceptanceRehearsalEnabled || signed==null || receipt==null || attemptId==null)
            return blocked;
        var scope = signed.scope().mapping();
        var identity = scope.identity();
        AppUser actor = currentAppUser().orElseThrow(() ->
                new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN,"App User required"));
        if (!actor.getId().equals(scope.intendedActorId()) || !projectId.equals(identity.projectId()) ||
                !workId.equals(identity.workId()) || !identity.grantId().equals(receipt.grantId()) ||
                !identity.recommendationId().equals(receipt.recommendationId()))
            return blocked;
        var rows = jdbc.query("""
                SELECT e.child_submission_id,e.wire_sha256
                FROM typed_mapping_v2_completion_evidence e
                JOIN typed_mapping_consent_bound_consumptions c
                  ON c.receipt_id=e.receipt_id AND c.request_id=e.request_id
                 AND c.grant_id=e.grant_id AND c.recommendation_id=e.recommendation_id
                JOIN typed_mapping_consent_bound_registry r
                  ON r.grant_id=e.grant_id AND r.recommendation_id=e.recommendation_id
                JOIN protected_submission_attempts a
                  ON a.attempt_id=e.attempt_id AND a.work_item_id=e.work_item_id
                 AND a.accepted_submission_id=e.child_submission_id AND a.wire_sha256=e.wire_sha256
                WHERE e.receipt_id=? AND e.request_id=? AND e.grant_id=? AND e.recommendation_id=?
                  AND e.attempt_id=? AND e.work_item_id=?
                  AND r.project_id=? AND r.work_item_id=e.work_item_id AND r.intended_actor_id=?
                  AND a.project_id=r.project_id AND a.actor_id=r.intended_actor_id
                  AND a.source_submission_id=? AND a.target_form_version_id=?
                  AND r.canonical_envelope_sha256=? AND r.signature_sha256=?
                """,(rs,n)->new CompletionRow(rs.getObject(1,UUID.class),rs.getString(2)),
                receipt.receiptId(),receipt.requestId(),receipt.grantId(),receipt.recommendationId(),
                attemptId,workId,projectId,actor.getId(),identity.sourceSubmissionId(),identity.targetFormVersionId(),
                completionDigest(ExplicitMappingConsentBoundEnvelope.canonicalBytes(signed.scope())),
                completionDigest(java.util.Base64.getUrlDecoder().decode(signed.signatureBase64Url())));
        if (rows.size()!=1) return blocked;
        // Reuse the owner/assignment and exact persisted completion byte oracle.
        // It takes form/source/work locks; no writes or fresh grant checks.
        var status = recordWorkService.protectedAttemptStatus(projectId,workId,attemptId);
        var row = rows.get(0);
        if (status.state()!=RecordWorkService.AttemptState.COMPLETED_VERIFIED ||
                status.completion()==null || !row.child().equals(status.completion().submissionId()) ||
                !row.wire().equals(status.attempt().wireSha256()))
            return blocked;
        return new ExplicitMappingMobileSignatureEvidenceService.Evidence(identity.grantId(),
                "MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY");
    }

    private static String completionDigest(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
    private record CompletionRow(UUID child,String wire) { }

    private record BoundPackage(String instanceId,String wireHash) { }

    private SubmissionXmlParser.ValidatedSubmission validateSubmission(FormVersion formVersion, String xmlContent) {
        try {
            Map<String, byte[]> datasets = new LinkedHashMap<>(
                    externalDatasetService.loadActiveDatasetContents(formVersion.getId()));
            datasets.putAll(
                    entityListDatasetService.loadReferencedEntityDatasets(formVersion).datasets());
            return xmlParser.parseAndValidate(
                    formVersion.getXmlContent(), xmlContent, datasets);
        } catch (RuntimeException e) {
            throw new IntakeException(
                    HttpStatus.BAD_REQUEST,
                    "Submission validation failed: " + safeMessage(e),
                    e);
        }
    }

    private FormVersion resolveFormVersion(XForm form, String submittedVersion) {
        if (submittedVersion != null && !submittedVersion.isBlank()) {
            // A named but unknown version MUST NOT be silently parsed with the
            // latest questionnaire: doing so can corrupt historical answers.
            return formVersionRepository
                    .findByFormIdAndVersion(form.getId(), submittedVersion)
                    .orElseThrow(() -> new IntakeException(
                            HttpStatus.BAD_REQUEST, "Unknown form version"));
        }
        return formVersionRepository.findLatestByFormId(form.getId())
                .orElseThrow(() -> new IntakeException(
                        HttpStatus.NOT_FOUND, "Published form version not found"));
    }

    private Optional<AppUser> currentAppUser() {
        try {
            return currentUserService.getCurrentUser()
                    .filter(AppUser.class::isInstance)
                    .map(AppUser.class::cast);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private void storeAttachments(
            Submission submission,
            MultiValueMap<String, MultipartFile> multipartFiles,
            String xmlContent) {
        if (multipartFiles == null) return;
        for (Map.Entry<String, List<MultipartFile>> entry : multipartFiles.entrySet()) {
            if ("xml_submission_file".equals(entry.getKey())) continue;
            if (entry.getValue() == null) continue;
            for (MultipartFile file : entry.getValue()) {
                if (file != null && !file.isEmpty()) {
                    try {
                        attachmentService.store(submission, file, xmlContent);
                    } catch (IOException e) {
                        throw new IntakeException(
                                HttpStatus.INTERNAL_SERVER_ERROR,
                                "Failed to store submission attachment: " + safeMessage(e),
                                e);
                    }
                }
            }
        }
    }

    private Map<String, Object> requestMetadata(
            HttpServletRequest request,
            String sourceClient) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("sourceClient", sourceClient);
        String userAgent = request.getHeader("User-Agent");
        String version = request.getHeader("X-OpenRosa-Version");
        if (userAgent != null && !userAgent.isBlank()) metadata.put("userAgent", userAgent);
        if (version != null && !version.isBlank()) metadata.put("openRosaVersion", version);
        return metadata;
    }

    private Map<String, Object> auditDetails(
            UUID projectId,
            XForm form,
            FormVersion formVersion,
            String instanceId,
            HttpServletRequest request) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("projectId", projectId.toString());
        details.put("formId", form.getId().toString());
        details.put("xmlFormId", form.getXmlns());
        details.put("formVersionId", formVersion.getId().toString());
        details.put("formVersion", formVersion.getVersion());
        details.put("instanceId", instanceId);
        details.put("source", detectSourceClient(request));
        return details;
    }

    private String detectSourceClient(HttpServletRequest request) {
        String userAgent = request.getHeader("User-Agent");
        String openRosaVersion = request.getHeader("X-OpenRosa-Version");
        String normalized = userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);

        if (normalized.contains("odk collect")) return "ODK Collect";
        if (normalized.contains("kobocollect")
                || normalized.contains("kobotoolbox")
                || normalized.contains("kobo collect")) return "KoboToolbox";
        if (normalized.contains("enketo")) return "Enketo";
        if (openRosaVersion != null && !openRosaVersion.isBlank()) return "OpenRosa Client";
        return "Unknown";
    }

    private static IntakeException intakeFailure(ResponseStatusException ex, String fallback) {
        return new IntakeException(HttpStatus.valueOf(ex.getStatusCode().value()),
                ex.getReason() == null ? fallback : ex.getReason());
    }

    private String safeMessage(Exception e) {
        return e.getMessage() == null || e.getMessage().isBlank()
                ? e.getClass().getSimpleName()
                : e.getMessage();
    }

    public record Receipt(
            Submission submission,
            String instanceId,
            boolean replacement,
            String sourceClient) {
    }

    public static class IntakeException extends RuntimeException {
        private final HttpStatus status;

        public IntakeException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public IntakeException(HttpStatus status, String message, Throwable cause) {
            super(message, cause);
            this.status = status;
        }

        public HttpStatus getStatus() {
            return status;
        }
    }
}
