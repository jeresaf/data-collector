package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.odk.platform.domain.AppUser;
import org.odk.platform.security.CurrentUserService;
import org.odk.platform.security.MobileAppUserDetails;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.UUID;

/** Mobile identity and assignment evidence only; no grant consumption or answer access. */
@Service
@RequiredArgsConstructor
public class ExplicitMappingMobileScopeService {
    private final JdbcTemplate jdbc;
    private final CurrentUserService users;

    public record Evidence(UUID actorId, UUID workId) {
        public boolean canReadHistoricalAnswers() { return false; }
        public boolean canTransfer() { return false; }
    }

    @Transactional(readOnly = true)
    public Evidence inspect(UUID project, UUID work, ExplicitMappingAuthorizationEnvelope.Scope scope) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() ||
                !(auth.getPrincipal() instanceof MobileAppUserDetails mobile) || !mobile.isEnabled())
            throw blocked();
        var user = users.getCurrentUser().orElseThrow(ExplicitMappingMobileScopeService::blocked);
        if (!(user instanceof AppUser actor) || !actor.getId().equals(mobile.appUserId()) ||
                scope == null || project == null || work == null ||
                !project.equals(scope.identity().projectId()) || !work.equals(scope.identity().workId()) ||
                !actor.getId().equals(scope.intendedActorId()))
            throw blocked();
        var identity = scope.identity();
        Integer matches = jdbc.queryForObject("""
                SELECT COUNT(*) FROM record_work_items w
                JOIN submissions src ON src.id=w.source_submission_id
                JOIN xforms form ON form.id=src.form_id
                JOIN form_versions historic ON historic.id=w.source_form_version_id
                JOIN form_versions target ON target.id=w.target_form_version_id
                JOIN projects p ON p.id=w.project_id
                JOIN app_users a ON a.id=w.assigned_app_user_id
                WHERE w.project_id=? AND w.id=? AND w.assigned_app_user_id=?
                  AND w.state='READY' AND w.work_type='AMENDMENT'
                  AND src.id=? AND src.submitted_by_id=a.id AND src.instance_id=?
                  AND w.target_form_version_id=? AND src.form_version_id=historic.id
                  AND historic.form_id=form.id AND target.form_id=form.id
                  AND form.project_id=p.id AND p.is_active=TRUE
                  AND form.is_active=TRUE AND form.is_published=TRUE AND target.is_published=TRUE
                  AND a.is_active=TRUE AND a.is_verified=TRUE
                  AND (a.locked_until IS NULL OR a.locked_until<=CURRENT_TIMESTAMP)
                  AND EXISTS (SELECT 1 FROM app_user_projects assignment
                    WHERE assignment.app_user_id=a.id AND assignment.project_id=p.id
                      AND assignment.status='ACTIVE'
                      AND (assignment.form_id IS NULL OR assignment.form_id=form.id))
                """, Integer.class, project, work, actor.getId(), identity.sourceSubmissionId(),
                identity.sourceInstanceId(), identity.targetFormVersionId());
        if (matches == null || matches != 1) throw blocked();
        return new Evidence(actor.getId(), work);
    }

    private static ResponseStatusException blocked() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Mobile mapping scope unavailable");
    }
}
