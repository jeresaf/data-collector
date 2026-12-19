package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Internal evidence ledger. No HTTP route or production verifier is installed.
 * Neither a ledger row nor a successful inspection authorizes answer access.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingVerifiedConsentLedger {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingAuthorizationContextService contexts;
    private final TypedMappingFinalDenialService denials;

    @Transactional(rollbackFor = Exception.class)
    public void register(UUID project, UUID work, UUID recommendation, String authorization,
                         ExplicitMappingConsentEvidenceService.Scope request,
                         String verifierReference, ExplicitMappingConsentVerification.Verifier verifier)
            throws Exception {
        if (verifier == null || verifierReference == null ||
                !verifierReference.matches("[A-Za-z0-9_.:-]{1,128}"))
            throw new IllegalArgumentException("Independent verifier required");
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        var candidate = contexts.inspect(project, work, recommendation, authorization, request);
        var scope = scope(candidate);
        if (count("typed_mapping_verified_consent", recommendation) != 0 ||
                count("typed_mapping_consent_withdrawals", recommendation) != 0)
            throw new IllegalStateException("Consent already registered or withdrawn");
        var finding = verifier.inspect(scope);
        var current = contexts.inspect(project, work, recommendation, authorization, request);
        if (!candidate.equals(current) ||
                count("typed_mapping_consent_withdrawals", recommendation) != 0 ||
                ExplicitMappingConsentVerification.inspect(scope, Instant.now(),
                        candidate.consentExpiresAt(), ignored -> finding)
                        != ExplicitMappingConsentVerification.Result.VERIFIED_EVIDENCE_ONLY)
            throw new IllegalStateException("Independent consent evidence unavailable or changed");
        var f = finding.orElseThrow();
        if (f.verifiedAt().getNano() != 0 || f.expiresAt().getNano() != 0 ||
                f.expiresAt().getEpochSecond() <= f.verifiedAt().getEpochSecond())
            throw new IllegalArgumentException("Whole-second consent validity required");
        int inserted = jdbc.update("""
                INSERT INTO typed_mapping_verified_consent
                (recommendation_id, project_id, work_item_id, source_submission_id,
                 target_form_version_id, intended_actor_id, manifest_sha256, attestation_sha256,
                 subject_reference_sha256, verification_evidence_sha256, verifier_reference,
                 verified_epoch_second, expires_epoch_second)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, recommendation, project, work, scope.sourceSubmissionId(),
                scope.targetFormVersionId(), scope.intendedActorId(), scope.manifestSha256(),
                scope.attestationSha256(), f.subjectReferenceSha256(), f.verificationEvidenceSha256(),
                verifierReference, f.verifiedAt().getEpochSecond(), f.expiresAt().getEpochSecond());
        if (inserted != 1) throw new IllegalStateException("Consent evidence registration failed");
    }

    public enum WithdrawalReason { CONSENT_WITHDRAWN, EVIDENCE_INVALID, SECURITY }

    public record WithdrawalReceipt(UUID recommendationId, String verificationEvidenceSha256,
                                    UUID recordedBy, WithdrawalReason reason) {
        public boolean canReadHistoricalAnswers() { return false; }
        public boolean canTransfer() { return false; }
    }

    @Transactional
    public WithdrawalReceipt withdraw(UUID project, UUID work, UUID recommendation,
                                      String authorization, String evidenceSha256,
                                      WithdrawalReason reason) {
        if (evidenceSha256 == null || !evidenceSha256.matches("[0-9a-f]{64}") || reason == null)
            throw new IllegalArgumentException("Exact verification fingerprint and reason required");
        denials.eligibility(project, work, recommendation, authorization);
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        // Use denial eligibility rather than positive consent context so a
        // previously withdrawn external attestation does not prevent a veto.
        var eligible = denials.eligibility(project, work, recommendation, authorization);
        var evidence = jdbc.query("""
                SELECT verification_evidence_sha256 FROM typed_mapping_verified_consent
                WHERE project_id=? AND work_item_id=? AND recommendation_id=?
                """, (rs, n) -> rs.getString(1), project, work, recommendation);
        if (evidence.size() != 1 || !evidenceSha256.equals(evidence.get(0)))
            throw new IllegalStateException("Exact existing verified consent required");
        var expected = new WithdrawalReceipt(recommendation, evidenceSha256,
                eligible.finalAuthorizerId(), reason);
        var existing = jdbc.query("""
                SELECT verification_evidence_sha256, recorded_by, reason
                FROM typed_mapping_verified_consent_withdrawals WHERE recommendation_id=?
                """, (rs, n) -> new WithdrawalReceipt(recommendation, rs.getString(1),
                rs.getObject(2, UUID.class), WithdrawalReason.valueOf(rs.getString(3))), recommendation);
        if (!existing.isEmpty()) {
            if (existing.size() != 1 || !expected.equals(existing.get(0)))
                throw new IllegalStateException("Withdrawal already recorded with different intent");
            return expected;
        }
        if (jdbc.update("""
                INSERT INTO typed_mapping_verified_consent_withdrawals
                (recommendation_id, verification_evidence_sha256, recorded_by, reason)
                VALUES (?, ?, ?, ?)
                """, recommendation, evidenceSha256, eligible.finalAuthorizerId(), reason.name()) != 1)
            throw new IllegalStateException("Withdrawal registration failed");
        return expected;
    }

    @Transactional(readOnly = true)
    public boolean hasCurrentEvidence(UUID project, UUID work, UUID recommendation, String authorization,
                                      ExplicitMappingConsentEvidenceService.Scope request) {
        var candidate = contexts.inspect(project, work, recommendation, authorization, request);
        var expected = scope(candidate);
        if (count("typed_mapping_consent_withdrawals", recommendation) != 0 ||
                count("typed_mapping_verified_consent_withdrawals", recommendation) != 0) return false;
        var rows = jdbc.query("""
                SELECT project_id, recommendation_id, work_item_id, source_submission_id,
                       target_form_version_id, intended_actor_id, manifest_sha256, attestation_sha256,
                       subject_reference_sha256, verification_evidence_sha256,
                       verified_epoch_second, expires_epoch_second
                FROM typed_mapping_verified_consent WHERE recommendation_id=?
                """, (rs, n) -> new ExplicitMappingConsentVerification.Finding(
                    new ExplicitMappingConsentVerification.Scope(rs.getObject(1, UUID.class),
                            rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                            rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                            rs.getObject(6, UUID.class), rs.getString(7), rs.getString(8)),
                    ExplicitMappingConsentVerification.Disposition.VERIFIED,
                    rs.getString(9), rs.getString(10), Instant.ofEpochSecond(rs.getLong(11)),
                    Instant.ofEpochSecond(rs.getLong(12))), recommendation);
        return rows.size() == 1 &&
                ExplicitMappingConsentVerification.inspect(expected, Instant.now(),
                        candidate.consentExpiresAt(), ignored -> Optional.of(rows.get(0)))
                        == ExplicitMappingConsentVerification.Result.VERIFIED_EVIDENCE_ONLY;
    }

    private int count(String table, UUID recommendation) {
        // Only constant internal table names are supplied.
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table +
                " WHERE recommendation_id=?", Integer.class, recommendation);
        if (n == null) throw new IllegalStateException("Consent ledger unavailable");
        return n;
    }

    static ExplicitMappingConsentVerification.Scope scope(
            ExplicitMappingAuthorizationContextService.Candidate c) {
        return new ExplicitMappingConsentVerification.Scope(c.projectId(), c.recommendationId(),
                c.workId(), c.sourceSubmissionId(), c.targetFormVersionId(), c.intendedActorId(),
                c.manifest().sha256(), c.consentEvidenceSha256());
    }
}
