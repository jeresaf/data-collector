package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Internal, answer-free candidate context derived from live server records.
 * External evidence remains an attestation, not verified consent or a grant.
 * This service has no issuer, endpoint, signing-key enrollment or use-stage
 * authorization. A future operational transaction must recheck every gate.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingAuthorizationContextService {
    private final JdbcTemplate jdbc;
    private final TypedMappingRecommendationService recommendations;
    private final NativeTypedMappingInspectionService nativeInspection;
    private final ExplicitMappingConsentEvidenceService consent;

    public record Candidate(UUID projectId, UUID workId, UUID recommendationId,
                            UUID sourceSubmissionId, UUID targetFormVersionId,
                            UUID originalReviewerId, UUID independentSignerId,
                            UUID intendedActorId, String sourceInstanceId,
                            String sourceXmlSha256, String recommendationSha256,
                            ExplicitMappingManifest manifest, String endorsementSha256,
                            String consentEvidenceSha256, Instant consentExpiresAt) {
        public boolean canReadHistoricalAnswers() { return false; }
        public boolean canIssueGrant() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canFinalize() { return false; }
        public boolean canSubmit() { return false; }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Candidate inspect(UUID project, UUID work, UUID recommendation, String authorization,
                             ExplicitMappingConsentEvidenceService.Scope scope) {
        // Reuse the established independent web-admin policy, bound proposal,
        // native compatibility, endorsement digest and current consent veto.
        var evidence = consent.inspect(project, work, recommendation, authorization, scope);
        if (!"EXTERNAL_CONSENT_ATTESTATION_ONLY_NO_GRANT".equals(evidence.state()) ||
                evidence.evidenceSha256() == null || evidence.expiresEpochSecond() == null ||
                evidence.expiresEpochSecond() <= Instant.now().getEpochSecond()) {
            throw blocked();
        }
        var proof = nativeInspection.inspectExplicit(project, work, recommendation,
                authorization, scope.manifest());
        var live = recommendations.context(project, work, authorization);
        if (!"REVIEWER_BOUND_NATIVE_SCHEMA_ONLY_NO_GRANT".equals(proof.state()) ||
                proof.fields().isEmpty() ||
                proof.fields().stream().anyMatch(field -> !"NATIVE_EXPLICIT_CANDIDATE_ONLY".equals(field.state())) ||
                !proof.independentSignerId().equals(live.reviewerId()) ||
                !scope.manifest().matchesScope(work, live.sourceSubmissionId(),
                        live.targetFormVersionId(), live.sourceXFormSha256(), live.targetXFormSha256())) {
            throw blocked();
        }

        // Do not accept an actor from a proposed envelope. For this conservative
        // evidence boundary, require the original submitter to be the current
        // assigned, active, verified app user with current form/project access.
        List<UUID> actors = jdbc.query("""
                SELECT w.assigned_app_user_id
                FROM record_work_items w
                JOIN submissions src ON src.id = w.source_submission_id
                JOIN app_users actor ON actor.id = w.assigned_app_user_id
                JOIN xforms form ON form.id = src.form_id
                JOIN projects project ON project.id = w.project_id
                WHERE w.project_id = ? AND w.id = ?
                  AND w.state = 'READY' AND w.work_type = 'AMENDMENT'
                  AND src.id = ? AND src.submitted_by_id = actor.id
                  AND form.project_id = w.project_id AND project.is_active = TRUE
                  AND actor.is_active = TRUE AND actor.is_verified = TRUE
                  AND (actor.locked_until IS NULL OR actor.locked_until <= CURRENT_TIMESTAMP)
                  AND EXISTS (
                      SELECT 1 FROM app_user_projects assignment
                      WHERE assignment.app_user_id = actor.id
                        AND assignment.project_id = w.project_id
                        AND assignment.status = 'ACTIVE'
                        AND (assignment.form_id IS NULL OR assignment.form_id = src.form_id)
                  )
                """, (rs, n) -> rs.getObject(1, UUID.class),
                project, work, live.sourceSubmissionId());
        if (actors.size() != 1 || actors.get(0).equals(proof.originatingReviewerId()) ||
                actors.get(0).equals(proof.independentSignerId())) {
            throw blocked();
        }
        return new Candidate(project, work, recommendation, live.sourceSubmissionId(),
                live.targetFormVersionId(), proof.originatingReviewerId(), proof.independentSignerId(),
                actors.get(0), live.sourceInstanceId(), live.sourceXmlSha256(),
                proof.recommendationEvidenceSha256(), scope.manifest(), scope.endorsementSha256(),
                evidence.evidenceSha256(), Instant.ofEpochSecond(evidence.expiresEpochSecond()));
    }

    private static ResponseStatusException blocked() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "Current explicit mapping evidence or assigned source owner unavailable");
    }
}
