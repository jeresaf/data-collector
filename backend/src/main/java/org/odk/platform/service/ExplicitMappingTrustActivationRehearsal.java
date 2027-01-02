package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.odk.platform.security.CurrentUserService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Rollback-only rotation exercise. No operational configuration, endpoint,
 * activation permission or committed trust changes. All writes and readback
 * are confined to one disposable transaction. Do not invoke with real keys.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingTrustActivationRehearsal {
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final CurrentUserService users;
    private final ExplicitMappingMutationLockService locks;
    private final ExplicitMappingCustodyPossessionLedger custody;
    private final ExplicitMappingTrustKeyResolver resolver;

    @org.springframework.beans.factory.annotation.Value("${odk.custody.rotation-rehearsal.enabled:false}")
    private boolean rehearsalEnabled;

    public record Evidence(String state) {
        public boolean trustedKeyRegistered() { return false; }
        public boolean canIssueGrant() { return false; }
        public boolean canTransfer() { return false; }
        public boolean canSubmit() { return false; }
    }

    public Evidence rehearseRotation(ExplicitMappingCustodyAttestation.Statement statement,
            String signature, byte[] verifierSpki, String verifierPin, String provider,
            String policy, UUID expectedWitness, String predecessorKey, String predecessorPin) {
        return rehearse(Kind.ROTATION_REVIEW,statement,signature,verifierSpki,verifierPin,
                provider,policy,expectedWitness,predecessorKey,predecessorPin);
    }

    public Evidence rehearseInitial(ExplicitMappingCustodyAttestation.Statement statement,
            String signature, byte[] verifierSpki, String verifierPin, String provider,
            String policy, UUID expectedWitness) {
        return rehearse(Kind.NEW_PROJECT_PILOT,statement,signature,verifierSpki,verifierPin,
                provider,policy,expectedWitness,null,null);
    }

    public Evidence rehearseCompromiseReplacement(ExplicitMappingCustodyAttestation.Statement statement,
            String signature, byte[] verifierSpki, String verifierPin, String provider,
            String policy, UUID expectedWitness, String predecessorKey, String predecessorPin) {
        return rehearse(Kind.COMPROMISE_REPLACEMENT,statement,signature,verifierSpki,verifierPin,
                provider,policy,expectedWitness,predecessorKey,predecessorPin);
    }

    private enum Kind { NEW_PROJECT_PILOT, ROTATION_REVIEW, COMPROMISE_REPLACEMENT }

    private Evidence rehearse(Kind kind, ExplicitMappingCustodyAttestation.Statement statement,
            String signature, byte[] verifierSpki, String verifierPin, String provider,
            String policy, UUID expectedWitness, String predecessorKey, String predecessorPin) {
        if (!rehearsalEnabled || TransactionSynchronizationManager.isActualTransactionActive() ||
                statement == null || expectedWitness == null ||
                (kind != Kind.NEW_PROJECT_PILOT &&
                    (predecessorKey == null || !predecessorKey.matches("[A-Za-z0-9_.:-]{1,64}") ||
                     predecessorPin == null || !predecessorPin.matches("[0-9a-f]{64}"))))
            throw rejected();
        UUID actor = users.getCurrentWebUser().orElseThrow(ExplicitMappingTrustActivationRehearsal::rejected).getId();
        if (!actor.equals(expectedWitness)) throw rejected();
        var ceremony = statement.scope().ceremony();
        UUID project = ceremony.projectId();
        if (kind != Kind.NEW_PROJECT_PILOT &&
                (predecessorKey.equals(ceremony.keyId()) || predecessorPin.equals(ceremony.keySha256()) ||
                 predecessorPin.equals(verifierPin)))
            throw rejected();
        var tx = new TransactionTemplate(transactions);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return tx.execute(status -> {
            // Set before any query or mutation. No success path can commit.
            status.setRollbackOnly();
            locks.lockProject(project);
            byte[] spki = custody.recheckAttestation(statement,signature,verifierSpki,verifierPin,provider,policy);
            var rows = jdbc.query("""
                    SELECT e.requester_user_id,r.reviewer_user_id,c.witness_user_id
                    FROM typed_mapping_key_enrollment_requests e
                    JOIN typed_mapping_key_enrollment_reviews r ON r.request_id=e.id
                    JOIN typed_mapping_key_ceremony_commitments c ON c.request_id=e.id
                    WHERE e.id=? AND e.project_id=? AND e.purpose=?
                    """, (rs,n)->new Participants(rs.getObject(1,UUID.class),
                        rs.getObject(2,UUID.class),rs.getObject(3,UUID.class)),ceremony.requestId(),project,kind.name());
            if (rows.size()!=1) throw rejected();
            var p = rows.get(0);
            if (!actor.equals(p.witness()) || p.proposer().equals(p.reviewer()) ||
                    p.proposer().equals(actor) || p.reviewer().equals(actor)) throw rejected();
            locks.lockWebUsers(List.of(p.proposer(),p.reviewer(),actor));
            var roles = jdbc.query("""
                    SELECT DISTINCT role_id FROM project_members
                    WHERE project_id=? AND user_id IN (?,?,?) ORDER BY role_id
                    """, (rs,n)->rs.getObject(1,UUID.class),project,p.proposer(),p.reviewer(),actor);
            if (roles.isEmpty()) throw rejected();
            for (UUID role : roles) {
                if (!role.equals(jdbc.queryForObject("SELECT id FROM roles WHERE id=? FOR UPDATE",
                        UUID.class,role))) throw rejected();
            }
            requireEligible(project,p.proposer(),false);
            requireEligible(project,p.reviewer(),true);
            requireEligible(project,actor,true);
            if (!Integer.valueOf(3).equals(jdbc.queryForObject("""
                    SELECT COUNT(DISTINCT LOWER(username)) FROM users WHERE id IN (?,?,?)
                    """,Integer.class,p.proposer(),p.reviewer(),actor)) ||
                    !Integer.valueOf(3).equals(jdbc.queryForObject("""
                    SELECT COUNT(DISTINCT LOWER(email)) FROM users WHERE id IN (?,?,?)
                    """,Integer.class,p.proposer(),p.reviewer(),actor))) throw rejected();
            if (kind == Kind.NEW_PROJECT_PILOT) {
                if (!Integer.valueOf(0).equals(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE project_id=?",Integer.class,project)))
                    throw rejected();
            } else {
                ExplicitMappingTrustKeyResolver.lockForEvidenceWrite(jdbc,project,predecessorKey);
                byte[] oldSpki = jdbc.queryForObject("""
                        SELECT public_key_spki FROM typed_mapping_trust_keys WHERE key_id=? AND project_id=?
                        """,byte[].class,predecessorKey,project);
                if (oldSpki==null || !predecessorPin.equals(ExplicitMappingCustodyAttestation.digest(oldSpki)))
                    throw rejected();
                if (kind == Kind.ROTATION_REVIEW &&
                        resolver.resolve(project,predecessorKey,Instant.now()).isEmpty()) throw rejected();
                if (kind == Kind.COMPROMISE_REPLACEMENT &&
                        !Integer.valueOf(1).equals(jdbc.queryForObject("""
                                SELECT COUNT(*) FROM typed_mapping_key_revocations
                                WHERE key_id=? AND reason='KEY_COMPROMISE'
                                """,Integer.class,predecessorKey))) throw rejected();
            }
            Instant now = Instant.now();
            Instant expiry = Instant.ofEpochSecond(statement.expiresAt());
            if (!now.isBefore(expiry)) throw rejected();
            if (jdbc.update("""
                    INSERT INTO typed_mapping_trust_keys
                    (key_id,project_id,public_key_spki,valid_from,valid_until,registered_by)
                    VALUES (?,?,?,?,?,?)
                    """,ceremony.keyId(),project,spki,Timestamp.from(now),Timestamp.from(expiry),actor)!=1)
                throw rejected();
            if (kind == Kind.ROTATION_REVIEW && jdbc.update("""
                    INSERT INTO typed_mapping_key_revocations (key_id,revoked_by,reason)
                    VALUES (?,?,'KEY_ROTATION')
                    """,predecessorKey,actor)!=1) throw rejected();
            String attestationHash = ExplicitMappingCustodyAttestation.digest(
                    ExplicitMappingCustodyAttestation.canonicalBytes(statement));
            if (jdbc.update("""
                    INSERT INTO typed_mapping_key_activation_audit
                    (request_id,project_id,key_id,predecessor_key_id,witness_user_id,
                     activation_kind,attestation_sha256,activated_epoch_second)
                    VALUES (?,?,?,?,?,?,?,?)
                    """,ceremony.requestId(),project,ceremony.keyId(),predecessorKey,actor,
                    kind.name(),attestationHash,now.getEpochSecond())!=1) throw rejected();
            Instant readback = Instant.now();
            if (resolver.resolve(project,ceremony.keyId(),readback).isEmpty() ||
                    (kind != Kind.NEW_PROJECT_PILOT && resolver.resolve(project,predecessorKey,readback).isPresent()) ||
                    !readback.isBefore(expiry) ||
                    !Integer.valueOf(1).equals(jdbc.queryForObject("""
                            SELECT COUNT(*) FROM typed_mapping_key_activation_audit
                            WHERE request_id=? AND key_id=? AND attestation_sha256=? AND activation_kind=?
                            """,Integer.class,ceremony.requestId(),ceremony.keyId(),attestationHash,kind.name())))
                throw rejected();
            return new Evidence(switch(kind) {
                case NEW_PROJECT_PILOT -> "INITIAL_ACTIVATION_REHEARSED_ROLLBACK_ONLY";
                case ROTATION_REVIEW -> "ROTATION_TRANSACTION_REHEARSED_ROLLBACK_ONLY";
                case COMPROMISE_REPLACEMENT -> "COMPROMISE_REPLACEMENT_REHEARSED_ROLLBACK_ONLY";
            });
        });
    }

    private void requireEligible(UUID project, UUID actor, boolean adminOnly) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM users u JOIN project_members m ON m.user_id=u.id
                JOIN roles r ON r.id=m.role_id JOIN projects p ON p.id=m.project_id
                WHERE u.id=? AND p.id=? AND u.is_active=TRUE AND u.is_verified=TRUE
                  AND p.is_active=TRUE AND m.is_active=TRUE AND r.is_active=TRUE
                  AND (r.project_id IS NULL OR r.project_id=p.id)
                  AND (r.name='PROJECT_ADMIN' OR (r.name='PROJECT_MANAGER' AND ?=FALSE))
                """,Integer.class,actor,project,adminOnly);
        if (n==null || n<1) throw rejected();
    }

    private record Participants(UUID proposer,UUID reviewer,UUID witness) {}
    private static IllegalStateException rejected() {
        return new IllegalStateException("Rotation rehearsal unavailable");
    }
}
