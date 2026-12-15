package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * M3D4B2A: independent reviewer RECOMMENDATIONS, not mapping grants.
 *
 * An authenticated web reviewer may record a conservative, append-only
 * recommendation for a READY amendment. A recommendation cannot read old
 * answers, authorize prefill, issue tokens, authorize a transfer, or submit.
 *
 * This is not the final signed authority ledger. Database administrators
 * can still alter rows; SQL immutability and signer trust are release gates.
 */
@Service
@RequiredArgsConstructor
public class TypedMappingRecommendationService {
    private final JdbcTemplate jdbc;
    private final TypedMappingReviewerEligibilityService reviewerEligibility;

    public enum Disposition { REENTER, LEAVE_EMPTY, ESCALATE_FOR_RULE_REVIEW }
    public enum ReasonCode {
        REENTER_REQUIRED, EXPLICIT_RULE_REVIEW_NEEDED, DO_NOT_TRANSFER
    }

    public record RecommendationRequest(
            String clientRequestId, ReasonCode reasonCode,
            Map<String, Disposition> fieldDecisions,
            String sourceXmlSha256, String sourceXFormSha256,
            String targetXFormSha256) { }

    public record RecommendationContext(
            UUID projectId, UUID workId, UUID reviewerId,
            UUID sourceSubmissionId, UUID targetFormVersionId, String sourceInstanceId,
            String sourceXmlSha256, String sourceXFormSha256, String targetXFormSha256,
            String state, boolean canApproveMapping, boolean canTransfer,
            boolean canSubmit) {
        public RecommendationContext {
            if (canApproveMapping || canTransfer || canSubmit) {
                throw new IllegalArgumentException("Reviewer context cannot grant migration rights");
            }
        }
    }

    public record RecommendationReceipt(
            UUID recommendationId, UUID projectId, UUID workId, UUID reviewerId,
            String evidenceSha256, String state, int reviewedPathCount,
            boolean canApproveMapping, boolean canReadHistoricalAnswers,
            boolean canTransfer, boolean canSubmit) {
        public RecommendationReceipt {
            if (canApproveMapping || canReadHistoricalAnswers || canTransfer || canSubmit) {
                throw new IllegalArgumentException("Recommendation cannot grant migration rights");
            }
        }
    }

    private record SourceData(
            UUID sourceSubmissionId, UUID targetFormVersionId, String sourceInstanceId,
            String sourceXml, String sourceXForm, String targetXForm) { }

    private record Existing(UUID id, String hash, ReasonCode reasonCode) { }

    private static final int MAX_RECOMMENDATIONS_PER_REVIEWER_WORK = 10;
    private static final int MAX_XML_CHARS = 8_388_608;
    private static final Pattern SAFE_PATH = Pattern.compile(
            "/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,11}");
    private static final Pattern SAFE_KEY = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    @Transactional(readOnly = true)
    public RecommendationContext context(
            UUID projectId, UUID workId, String authorization) {
        var reviewer = reviewerEligibility.inspect(projectId, workId, authorization);
        SourceData data = sourceData(projectId, workId);
        return new RecommendationContext(
                projectId, workId, reviewer.reviewerId(),
                data.sourceSubmissionId(), data.targetFormVersionId(),
                data.sourceInstanceId(), sha256(data.sourceXml()),
                sha256(data.sourceXForm()), sha256(data.targetXForm()),
                "REVIEW_RECOMMENDATION_ONLY", false, false, false);
    }

    /**
     * Acquires the current READY work row lock, checks current role/identity and
     * exact source/target fingerprints, then atomically inserts recommendation
     * header and normalized field dispositions. Same idempotency key with
     * different content is always 409, never an overwrite.
     */
    @Transactional
    public RecommendationReceipt record(
            UUID projectId, UUID workId, String authorization,
            RecommendationRequest request) {
        if (request == null || request.clientRequestId() == null ||
                !SAFE_KEY.matcher(request.clientRequestId()).matches() ||
                request.reasonCode() == null || request.fieldDecisions() == null ||
                request.fieldDecisions().isEmpty() ||
                request.fieldDecisions().size() > 30) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A bounded reviewer recommendation is required");
        }
        Map<String, Disposition> decisions = new TreeMap<>();
        for (var entry : request.fieldDecisions().entrySet()) {
            String path = entry.getKey();
            if (path == null || path.length() > 255 ||
                    !SAFE_PATH.matcher(path).matches() || entry.getValue() == null ||
                    decisions.put(path, entry.getValue()) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Invalid reviewer path decision");
            }
        }
        boolean escalating = decisions.containsValue(Disposition.ESCALATE_FOR_RULE_REVIEW);
        if ((request.reasonCode() == ReasonCode.EXPLICIT_RULE_REVIEW_NEEDED) != escalating) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Escalation reason and field decisions disagree");
        }
        if (request.sourceXmlSha256() == null || request.sourceXFormSha256() == null ||
                request.targetXFormSha256() == null ||
                !SHA256.matcher(request.sourceXmlSha256()).matches() ||
                !SHA256.matcher(request.sourceXFormSha256()).matches() ||
                !SHA256.matcher(request.targetXFormSha256()).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Exact source and target fingerprints are required");
        }

        // The lock serializes completion of the same work with this new
        // recommendation operation. It does NOT lock source/form mutations,
        // which must be rechecked by eventual grant/submit authority.
        List<UUID> locked = jdbc.query("""
                SELECT id FROM record_work_items
                WHERE id = ? AND project_id = ? AND state = 'READY'
                FOR UPDATE
                """, (rs, row) -> rs.getObject("id", UUID.class), workId, projectId);
        if (locked.size() != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Work is no longer eligible for review");
        }

        RecommendationContext live = context(projectId, workId, authorization);
        if (!live.sourceXmlSha256().equals(request.sourceXmlSha256()) ||
                !live.sourceXFormSha256().equals(request.sourceXFormSha256()) ||
                !live.targetXFormSha256().equals(request.targetXFormSha256())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Historical record or form versions changed");
        }

        String digest = digest(live, request.clientRequestId(),
                request.reasonCode(), decisions);
        List<Existing> prior = jdbc.query("""
                SELECT id, evidence_sha256, reason_code
                FROM typed_mapping_review_recommendations
                WHERE work_item_id = ? AND reviewer_user_id = ? AND client_request_id = ?
                """, (rs, row) -> new Existing(
                rs.getObject("id", UUID.class),
                rs.getString("evidence_sha256"),
                ReasonCode.valueOf(rs.getString("reason_code"))),
                workId, live.reviewerId(), request.clientRequestId());
        if (!prior.isEmpty()) {
            Existing existing = prior.get(0);
            Map<String, Disposition> stored = storedDecisions(existing.id());
            if (!existing.hash().equals(digest) ||
                    existing.reasonCode() != request.reasonCode() ||
                    !stored.equals(decisions)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Reviewer idempotency key cannot be reused with changed decisions");
            }
            return receipt(existing.id(), live, digest, stored.size());
        }

        // Even a valid reviewer must not create unbounded immutable evidence
        // for the same work item by rotating client request IDs. The READY
        // work row lock above serializes this count with other writers.
        Integer priorCount = jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_review_recommendations
                WHERE work_item_id = ? AND reviewer_user_id = ?
                """, Integer.class, workId, live.reviewerId());
        if (priorCount == null || priorCount >= MAX_RECOMMENDATIONS_PER_REVIEWER_WORK) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Reviewer recommendation limit reached for work item");
        }

        UUID recommendationId = UUID.randomUUID();
        try {
            jdbc.update("""
                    INSERT INTO typed_mapping_review_recommendations
                    (id, project_id, work_item_id, reviewer_user_id,
                     client_request_id, reason_code, source_submission_id,
                     source_instance_id, target_form_version_id,
                     source_xml_sha256, source_xform_sha256, target_xform_sha256,
                     evidence_sha256)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    recommendationId, projectId, workId, live.reviewerId(),
                    request.clientRequestId(), request.reasonCode().name(),
                    live.sourceSubmissionId(), live.sourceInstanceId(),
                    live.targetFormVersionId(), live.sourceXmlSha256(),
                    live.sourceXFormSha256(), live.targetXFormSha256(), digest);
            for (var decision : decisions.entrySet()) {
                jdbc.update("""
                        INSERT INTO typed_mapping_review_fields
                        (recommendation_id, target_path, disposition)
                        VALUES (?, ?, ?)
                        """, recommendationId, decision.getKey(), decision.getValue().name());
            }
        } catch (DuplicateKeyException exception) {
            // An independent transaction may have committed the same key.
            // Fail closed instead of merging or overwriting decisions.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Concurrent reviewer recommendation already recorded", exception);
        }

        if (!storedDecisions(recommendationId).equals(decisions)) {
            throw new IllegalStateException("Stored reviewer evidence differs from request");
        }
        return receipt(recommendationId, live, digest, decisions.size());
    }

    public record ExplicitProposalRequest(String recommendationEvidenceSha256, ExplicitMappingManifest manifest) { }
    public record ExplicitProposalReceipt(UUID recommendationId, String manifestSha256,
            String recommendationEvidenceSha256, String state, boolean canTransfer, boolean canSubmit) {
        public ExplicitProposalReceipt {
            if (canTransfer || canSubmit) throw new IllegalArgumentException("Proposal is not authority");
        }
    }

    @Transactional
    public ExplicitProposalReceipt bindExplicitProposal(UUID projectId, UUID workId, UUID recommendationId,
            String authorization, ExplicitProposalRequest request) {
        // Authenticate before locking; recheck under the same READY row lock used by denials.
        context(projectId, workId, authorization);
        lockReadyWork(jdbc, projectId, workId);
        var live = context(projectId, workId, authorization);
        if (request == null || request.manifest() == null ||
                !request.manifest().matchesScope(workId, live.sourceSubmissionId(), live.targetFormVersionId(),
                        live.sourceXFormSha256(), live.targetXFormSha256()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Explicit proposal scope differs");
        var rows = jdbc.query("""
                SELECT client_request_id, reason_code, evidence_sha256, source_xml_sha256
                FROM typed_mapping_review_recommendations
                WHERE id=? AND project_id=? AND work_item_id=? AND reviewer_user_id=?
                """, (rs, n) -> List.of(rs.getString(1), rs.getString(2),
                    rs.getString(3), rs.getString(4)),
                recommendationId, projectId, workId, live.reviewerId());
        if (rows.size() != 1)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Reviewer recommendation unavailable");
        var row = rows.get(0);
        var decisions = storedDecisions(recommendationId);
        if (!ReasonCode.EXPLICIT_RULE_REVIEW_NEEDED.name().equals(row.get(1)) ||
                !live.sourceXmlSha256().equals(row.get(3)) ||
                !row.get(2).equals(request.recommendationEvidenceSha256()) ||
                !row.get(2).equals(digest(live, row.get(0), ReasonCode.EXPLICIT_RULE_REVIEW_NEEDED, decisions)))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Recommendation evidence changed");
        var targets = decisions.entrySet().stream()
                .filter(e -> e.getValue() == Disposition.ESCALATE_FOR_RULE_REVIEW)
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        var manifest = request.manifest();
        if (!targets.equals(manifest.rules().stream().map(ExplicitMappingManifest.FieldRule::targetPath)
                .collect(java.util.stream.Collectors.toSet())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Explicit proposal differs from review destinations");
        requireNoDenial(jdbc, recommendationId);
        String canonical = new String(manifest.canonicalBytes(), StandardCharsets.US_ASCII);
        String hash = manifest.sha256();
        var prior = jdbc.query("""
                SELECT manifest_sha256, manifest_canonical, recommendation_sha256, recorded_by
                FROM typed_mapping_explicit_proposals WHERE recommendation_id=?
                """, (rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class).toString()), recommendationId);
        var expected = List.of(hash, canonical, row.get(2), live.reviewerId().toString());
        if (prior.isEmpty()) {
            jdbc.update("""
                    INSERT INTO typed_mapping_explicit_proposals
                    (recommendation_id, manifest_sha256, manifest_canonical, recommendation_sha256, recorded_by)
                    VALUES (?,?,?,?,?)
                    """, recommendationId, hash, canonical, row.get(2), live.reviewerId());
        } else if (prior.size() != 1 || !prior.get(0).equals(expected)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Explicit proposal cannot be replaced");
        }
        return new ExplicitProposalReceipt(recommendationId, hash, row.get(2),
                "RECORDED_EXPLICIT_PROPOSAL_NO_GRANT", false, false);
    }

    static void lockReadyWork(JdbcTemplate jdbc, UUID projectId, UUID workId) {
        var locks = jdbc.query("""
                SELECT id FROM record_work_items WHERE id=? AND project_id=? AND state='READY'
                FOR UPDATE
                """, (rs, n) -> rs.getObject(1, UUID.class), workId, projectId);
        if (locks.size() != 1)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Work is not ready");
    }

    static void requireNoDenial(JdbcTemplate jdbc, UUID recommendationId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_final_denials WHERE recommendation_id=?",
                Integer.class, recommendationId);
        if (count == null || count != 0)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Recommendation has a final denial veto");
    }

    // Keep raw source data private to the recommendation service. This rehearsal
    // is invoked only after committed mobile evidence inspection in the same snapshot.
    boolean rehearseRestrictedValues(ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt,
            NativeTypedMappingInspectionService nativeInspection, String expectedDeliveryCommitment) {
        var identity = envelope.scope().mapping().identity();
        var data = sourceData(identity.projectId(), identity.workId());
        return identity.sourceSubmissionId().equals(data.sourceSubmissionId()) &&
                identity.targetFormVersionId().equals(data.targetFormVersionId()) &&
                identity.sourceInstanceId().equals(data.sourceInstanceId()) &&
                nativeInspection.rehearseRestrictedValues(envelope, receipt, data.sourceXForm(),
                        data.targetXForm(), data.sourceXml(), expectedDeliveryCommitment);
    }

    // Exact target comes from the server-owned historical work scope.
    boolean rehearseAmendmentPackage(ExplicitMappingAuthorizationEnvelope.Scope scope,
            String submitted, String instanceId) {
        var id = scope.identity();
        var data = sourceData(id.projectId(), id.workId());
        return id.sourceSubmissionId().equals(data.sourceSubmissionId()) &&
                id.targetFormVersionId().equals(data.targetFormVersionId()) &&
                id.sourceInstanceId().equals(data.sourceInstanceId()) &&
                ExplicitMappingAmendmentPackageProbe.accepts(data.targetXForm(), submitted, scope, instanceId);
    }

    // Package-internal, answer-free fingerprint projection for mobile evidence.
    // Caller must independently establish mobile identity and assignment.
    boolean matchesLiveFingerprints(SignedMappingGrantVerifier.Grant identity) {
        var data = sourceData(identity.projectId(), identity.workId());
        return data.sourceSubmissionId().equals(identity.sourceSubmissionId()) &&
                data.targetFormVersionId().equals(identity.targetFormVersionId()) &&
                data.sourceInstanceId().equals(identity.sourceInstanceId()) &&
                sha256(data.sourceXml()).equals(identity.sourceXmlSha256()) &&
                sha256(data.sourceXForm()).equals(identity.sourceXFormSha256()) &&
                sha256(data.targetXForm()).equals(identity.targetXFormSha256());
    }

    // Read-only integrity of the recorded recommendation and bound proposal.
    // This does not establish caller eligibility or native mapping authority.
    boolean matchesRecordedProposal(ExplicitMappingAuthorizationEnvelope.Scope scope) {
        var id = scope.identity();
        var rows = jdbc.query("""
                SELECT r.client_request_id, r.reason_code, r.evidence_sha256,
                       r.source_submission_id, r.target_form_version_id, r.source_instance_id,
                       r.source_xml_sha256, r.source_xform_sha256, r.target_xform_sha256,
                       p.manifest_sha256, p.manifest_canonical, p.recommendation_sha256, p.recorded_by
                FROM typed_mapping_review_recommendations r
                JOIN typed_mapping_explicit_proposals p ON p.recommendation_id=r.id
                WHERE r.id=? AND r.project_id=? AND r.work_item_id=? AND r.reviewer_user_id=?
                """, (rs, n) -> new RecordedProposal(rs.getString(1), rs.getString(2), rs.getString(3),
                    new RecommendationContext(id.projectId(), id.workId(), id.originalReviewerId(),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getString(9),
                        "REVIEW_RECOMMENDATION_ONLY", false, false, false),
                    rs.getString(10), rs.getString(11), rs.getString(12), rs.getObject(13, UUID.class)),
                id.recommendationId(), id.projectId(), id.workId(), id.originalReviewerId());
        if (rows.size()!=1) return false;
        var row = rows.get(0);
        var ctx = row.context();
        var manifest = scope.manifest();
        if (!ReasonCode.EXPLICIT_RULE_REVIEW_NEEDED.name().equals(row.reason()) ||
                row.requestId()==null || !SAFE_KEY.matcher(row.requestId()).matches() ||
                !id.recommendationEvidenceSha256().equals(row.digest()) ||
                !id.recommendationEvidenceSha256().equals(row.proposalDigest()) ||
                !id.originalReviewerId().equals(row.recordedBy()) ||
                !id.sourceSubmissionId().equals(ctx.sourceSubmissionId()) ||
                !id.targetFormVersionId().equals(ctx.targetFormVersionId()) ||
                !id.sourceInstanceId().equals(ctx.sourceInstanceId()) ||
                !id.sourceXmlSha256().equals(ctx.sourceXmlSha256()) ||
                !id.sourceXFormSha256().equals(ctx.sourceXFormSha256()) ||
                !id.targetXFormSha256().equals(ctx.targetXFormSha256()) ||
                !manifest.sha256().equals(row.manifestHash()) ||
                !new String(manifest.canonicalBytes(), StandardCharsets.US_ASCII).equals(row.canonical()))
            return false;
        var decisions = storedDecisions(id.recommendationId());
        if (decisions.isEmpty() || decisions.size()>30 ||
                !row.digest().equals(digest(ctx, row.requestId(), ReasonCode.EXPLICIT_RULE_REVIEW_NEEDED, decisions)))
            return false;
        var targets = decisions.entrySet().stream()
                .filter(e -> e.getValue()==Disposition.ESCALATE_FOR_RULE_REVIEW)
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        return targets.equals(manifest.rules().stream().map(ExplicitMappingManifest.FieldRule::targetPath)
                .collect(java.util.stream.Collectors.toSet()));
    }

    private record RecordedProposal(String requestId, String reason, String digest,
            RecommendationContext context, String manifestHash, String canonical,
            String proposalDigest, UUID recordedBy) { }

    private SourceData sourceData(UUID projectId, UUID workId) {
        List<SourceData> matches = jdbc.query("""
                SELECT w.source_submission_id, w.source_instance_id, w.target_form_version_id,
                       src.xml_content AS source_xml,
                       historic.xml_content AS source_xform,
                       target.xml_content AS target_xform
                FROM record_work_items w
                JOIN submissions src ON src.id = w.source_submission_id
                JOIN form_versions historic ON historic.id = w.source_form_version_id
                JOIN form_versions target ON target.id = w.target_form_version_id
                JOIN xforms form ON form.id = src.form_id
                WHERE w.project_id = ? AND w.id = ?
                  AND w.state = 'READY' AND w.work_type = 'AMENDMENT'
                  AND src.instance_id = w.source_instance_id
                  AND src.form_version_id = historic.id
                  AND historic.form_id = src.form_id
                  AND target.form_id = src.form_id
                  AND form.project_id = w.project_id
                  AND form.is_published = TRUE AND form.is_active = TRUE
                  AND target.is_published = TRUE
                  AND src.xml_content IS NOT NULL AND LENGTH(TRIM(src.xml_content)) > 0
                  AND historic.xml_content IS NOT NULL
                      AND LENGTH(TRIM(historic.xml_content)) > 0
                  AND target.xml_content IS NOT NULL
                      AND LENGTH(TRIM(target.xml_content)) > 0
                """, (rs, row) -> new SourceData(
                    rs.getObject("source_submission_id", UUID.class),
                    rs.getObject("target_form_version_id", UUID.class),
                    rs.getString("source_instance_id"),
                    rs.getString("source_xml"),
                    rs.getString("source_xform"),
                    rs.getString("target_xform")),
                projectId, workId);
        if (matches.size() != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Eligible reviewer source context unavailable");
        }
        return matches.get(0);
    }

    private Map<String, Disposition> storedDecisions(UUID id) {
        Map<String, Disposition> fields = new LinkedHashMap<>();
        jdbc.query("""
                SELECT target_path, disposition
                FROM typed_mapping_review_fields
                WHERE recommendation_id = ?
                ORDER BY target_path
                """, (ResultSet rs) -> {
            String path = rs.getString("target_path");
            Disposition disposition = Disposition.valueOf(rs.getString("disposition"));
            if (fields.put(path, disposition) != null) {
                throw new IllegalStateException("Duplicate stored field review decision");
            }
        }, id);
        return fields;
    }

    private RecommendationReceipt receipt(
            UUID id, RecommendationContext ctx, String digest, int count) {
        return new RecommendationReceipt(id, ctx.projectId(), ctx.workId(),
                ctx.reviewerId(), digest, "RECORDED_NON_AUTHORITATIVE", count,
                false, false, false, false);
    }

    private static String sha256(String text) {
        if (text == null || text.isBlank() || text.length() > MAX_XML_CHARS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Historical source or form exceeds safe reviewer fingerprint bounds");
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(
                    md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String digest(
            RecommendationContext ctx, String key, ReasonCode reason,
            Map<String, Disposition> decisions) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String value : List.of("DC_TYPED_REVIEW_RECOMMENDATION_V1",
                    ctx.projectId().toString(), ctx.workId().toString(),
                    ctx.reviewerId().toString(), ctx.sourceSubmissionId().toString(),
                    ctx.sourceInstanceId(), ctx.targetFormVersionId().toString(),
                    ctx.sourceXmlSha256(), ctx.sourceXFormSha256(),
                    ctx.targetXFormSha256(), key, reason.name())) {
                updatePart(md, value);
            }
            for (var entry : decisions.entrySet()) {
                updatePart(md, entry.getKey());
                updatePart(md, entry.getValue().name());
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void updatePart(MessageDigest md, String value) {
        byte[] part = value.getBytes(StandardCharsets.UTF_8);
        md.update(ByteBuffer.allocate(4).putInt(part.length).array());
        md.update(part);
    }
}
