package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Shared parent-row locks for U06 evidence use and the mutations that can
 * invalidate its scope. Call only inside an existing write transaction.
 *
 * Lock order for restricted evidence use:
 * project -> READY work -> mobile actor -> web reviewers -> reviewer roles -> signing key.
 * Mutation services acquire the project row before changing form schemas,
 * mobile assignments, or project memberships. Identity changes serialize on
 * their own users/app_users rows, which evidence use locks explicitly.
 *
 * This coordinates application writers; direct database writes that bypass
 * these services remain outside the guarantee and must be denied operationally.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingMutationLockService {
    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProject(UUID projectId) {
        if (projectId == null) throw new IllegalStateException("Project scope unavailable");
        List<UUID> rows = jdbc.query(
                "SELECT id FROM projects WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), projectId);
        if (rows.size() != 1) throw new IllegalStateException("Project scope unavailable");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProjectForForm(UUID formId) {
        UUID projectId = jdbc.query(
                "SELECT project_id FROM xforms WHERE id=?",
                (rs, row) -> rs.getObject(1, UUID.class), formId)
                .stream().findFirst().orElseThrow(() ->
                        new IllegalStateException("Form scope unavailable"));
        lockProject(projectId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProjectForVersion(UUID versionId) {
        UUID projectId = jdbc.query("""
                SELECT f.project_id
                FROM form_versions v
                JOIN xforms f ON f.id=v.form_id
                WHERE v.id=?
                """, (rs, row) -> rs.getObject(1, UUID.class), versionId)
                .stream().findFirst().orElseThrow(() ->
                        new IllegalStateException("Form version scope unavailable"));
        lockProject(projectId);
    }

    /**
     * Called after the project lock, before the work lock, to match
     * protected amendment intake's form/source lock order. Recheck the
     * exact server-owned relation after the locks have been acquired.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockAmendmentFormAndSource(UUID projectId, UUID sourceId, UUID targetVersionId) {
        if (projectId == null || sourceId == null || targetVersionId == null)
            throw new IllegalStateException("Amendment scope unavailable");
        String scopeSql = """
                SELECT f.id FROM submissions s
                JOIN xforms f ON f.id=s.form_id
                JOIN form_versions v ON v.form_id=f.id
                WHERE s.id=? AND f.project_id=? AND v.id=?
                """;
        var forms = jdbc.query(scopeSql, (rs, row) -> rs.getObject(1, UUID.class),
                sourceId, projectId, targetVersionId);
        if (forms.size()!=1) throw new IllegalStateException("Amendment scope unavailable");
        UUID form = forms.get(0);
        var formRows = jdbc.query("SELECT id FROM xforms WHERE id=? AND project_id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), form, projectId);
        var sourceRows = jdbc.query("SELECT id FROM submissions WHERE id=? AND form_id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), sourceId, form);
        if (formRows.size()!=1 || sourceRows.size()!=1 ||
                !forms.equals(jdbc.query(scopeSql, (rs, row) -> rs.getObject(1, UUID.class),
                        sourceId, projectId, targetVersionId)))
            throw new IllegalStateException("Amendment scope unavailable");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockMobileActor(UUID actorId) {
        if (actorId == null) throw new IllegalStateException("Mobile actor unavailable");
        List<UUID> rows = jdbc.query(
                "SELECT id FROM app_users WHERE id=? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), actorId);
        if (rows.size() != 1) throw new IllegalStateException("Mobile actor unavailable");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockWebUsers(List<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) throw new IllegalStateException("Reviewer identity unavailable");
        List<UUID> ordered = userIds.stream().distinct()
                .sorted(java.util.Comparator.comparing(UUID::toString)).toList();
        for (UUID userId : ordered) {
            List<UUID> rows = jdbc.query(
                    "SELECT id FROM users WHERE id=? FOR UPDATE",
                    (rs, row) -> rs.getObject(1, UUID.class), userId);
            if (rows.size() != 1) throw new IllegalStateException("Reviewer identity unavailable");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockReviewerRoles(UUID projectId, List<UUID> reviewerIds) {
        if (projectId == null || reviewerIds == null || reviewerIds.size() < 2 ||
                reviewerIds.get(0) == null || reviewerIds.get(1) == null)
            throw new IllegalStateException("Reviewer role scope unavailable");
        List<UUID> roles = jdbc.query("""
                SELECT DISTINCT role_id
                FROM project_members
                WHERE project_id=? AND user_id IN (?,?)
                ORDER BY role_id
                """, (rs, row) -> rs.getObject(1, UUID.class),
                projectId, reviewerIds.get(0), reviewerIds.get(1));
        if (roles.isEmpty()) throw new IllegalStateException("Reviewer role scope unavailable");
        for (UUID roleId : roles) {
            List<UUID> rows = jdbc.query(
                    "SELECT id FROM roles WHERE id=? FOR UPDATE",
                    (rs, row) -> rs.getObject(1, UUID.class), roleId);
            if (rows.size() != 1) throw new IllegalStateException("Reviewer role scope unavailable");
        }
    }
}
