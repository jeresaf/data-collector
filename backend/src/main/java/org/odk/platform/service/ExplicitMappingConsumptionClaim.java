package org.odk.platform.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import java.util.UUID;

/** Transactional reservation shared by both evidence-only consumption writers.
 * Must be called inside the same transaction as the conditional consumption insert.
 * A reservation alone grants no rights and cannot be used as a delivery receipt.
 */
final class ExplicitMappingConsumptionClaim {
    private ExplicitMappingConsumptionClaim() { }
    enum Protocol { V1, V2 }

    static void reserve(JdbcTemplate jdbc, UUID request, UUID recommendation,
            UUID grant, UUID receipt, Protocol protocol) {
        try {
            int inserted = jdbc.update("""
                    INSERT INTO typed_mapping_consumption_claims
                    (request_id, recommendation_id, grant_id, receipt_id, protocol)
                    VALUES (?,?,?,?,?)
                    """, request, recommendation, grant, receipt, protocol.name());
            if (inserted != 1) throw new IllegalStateException("Mapping claim unavailable");
        } catch (DataIntegrityViolationException rejected) {
            throw new IllegalStateException("Mapping claim unavailable");
        }
    }
}
