package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import java.time.Instant;
import java.util.UUID;

/**
 * Mobile-authenticated single-use evidence rehearsal. No answer extraction,
 * endpoint or production authority. Work and key locks are a foundation,
 * not proof of serialization against every administrative mutation.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingConsentBoundConsumptionService {
    private final JdbcTemplate jdbc;
    private final ExplicitMappingMobileSignatureEvidenceService verifier;
    private final ExplicitMappingMobileScopeService mobile;

    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public ExplicitMappingConsumptionService.Receipt record(UUID project, UUID work,
            ExplicitMappingConsentBoundEnvelope.Envelope envelope, UUID requestId) {
        if (envelope == null || requestId == null || requestId.equals(new UUID(0, 0)))
            throw new IllegalArgumentException("Exact V2 envelope and request required");
        var scope = envelope.scope().mapping();
        var identity = scope.identity();
        mobile.inspect(project, work, scope);
        TypedMappingRecommendationService.lockReadyWork(jdbc, project, work);
        var keyLocks = jdbc.query("""
                SELECT key_id FROM typed_mapping_trust_keys
                WHERE project_id=? AND key_id=? FOR UPDATE
                """, (rs,n) -> rs.getString(1), project, identity.signingKeyId());
        if (keyLocks.size()!=1) throw new IllegalStateException("Current key unavailable");
        var proof = verifier.inspectV2(project, work, envelope);
        if (!"MOBILE_REGISTERED_V2_EVIDENCE_ONLY_NO_AUTHORITY".equals(proof.state()))
            throw new IllegalStateException("Current V2 evidence unavailable");
        Instant now = Instant.now();
        if (!now.isBefore(identity.expiresAt()) ||
                !now.isBefore(envelope.scope().consent().expiresAt()))
            throw new IllegalStateException("V2 evidence expired");
        UUID receipt = UUID.randomUUID();
        ExplicitMappingConsumptionClaim.reserve(jdbc, requestId, identity.recommendationId(),
                identity.grantId(), receipt, ExplicitMappingConsumptionClaim.Protocol.V2);
        int inserted = jdbc.update("""
                INSERT INTO typed_mapping_consent_bound_consumptions
                (grant_id, recommendation_id, request_id, receipt_id)
                SELECT r.grant_id, r.recommendation_id, ?, ?
                FROM typed_mapping_consent_bound_registry r
                JOIN typed_mapping_verified_consent c ON c.recommendation_id=r.recommendation_id
                JOIN typed_mapping_trust_keys k ON k.key_id=r.signing_key_id
                WHERE r.grant_id=? AND r.recommendation_id=? AND r.project_id=?
                  AND r.work_item_id=? AND r.intended_actor_id=?
                  AND r.verification_evidence_sha256=c.verification_evidence_sha256
                  AND c.expires_epoch_second>? AND k.project_id=r.project_id
                  AND k.valid_from<=CURRENT_TIMESTAMP AND k.valid_until>CURRENT_TIMESTAMP
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_key_revocations x WHERE x.key_id=k.key_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_final_denials x WHERE x.recommendation_id=r.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_verified_consent_withdrawals x WHERE x.recommendation_id=r.recommendation_id)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_explicit_consumptions x
                      WHERE x.recommendation_id=r.recommendation_id OR x.request_id=?)
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_consent_bound_consumptions x
                      WHERE x.recommendation_id=r.recommendation_id OR x.request_id=?)
                """, requestId, receipt, identity.grantId(), identity.recommendationId(), project,
                work, scope.intendedActorId(), now.getEpochSecond(), requestId, requestId);
        if (inserted!=1) throw new IllegalStateException("V2 evidence consumption blocked");
        return new ExplicitMappingConsumptionService.Receipt(receipt, identity.grantId(),
                identity.recommendationId(), requestId);
    }
}
