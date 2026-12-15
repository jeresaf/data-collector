package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only selection of a previously trusted, currently valid project key.
 * Enrollment requests and ceremony commitments alone never establish trust.
 * No private key, enrollment, rotation or revocation writer is exposed.
 * A future issuer must repeat this check within its registration transaction.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingTrustKeyResolver {
    private final JdbcTemplate jdbc;
    private static final byte[] PREFIX = {
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    @Transactional(readOnly = true)
    public Optional<ExplicitMappingEvidenceSigner.KeyScope> resolve(
            UUID projectId, String keyId, Instant now) {
        if (projectId == null || projectId.equals(new UUID(0, 0)) ||
                keyId == null || !keyId.matches("[A-Za-z0-9_.:-]{1,64}") || now == null) {
            return Optional.empty();
        }
        var rows = jdbc.query("""
                SELECT k.public_key_spki, k.valid_from, k.valid_until
                FROM typed_mapping_trust_keys k
                JOIN projects p ON p.id = k.project_id
                WHERE k.project_id = ? AND k.key_id = ? AND k.algorithm = 'Ed25519'
                  AND p.is_active = TRUE
                  AND NOT EXISTS (
                      SELECT 1 FROM typed_mapping_key_revocations r WHERE r.key_id = k.key_id
                  )
                """, (rs, n) -> decode(projectId, keyId, rs.getBytes(1),
                        rs.getTimestamp(2).toInstant(), rs.getTimestamp(3).toInstant(), now),
                projectId, keyId);
        return rows.size() == 1 ? rows.get(0) : Optional.empty();
    }

    /** Work lock first, then key lock. V20 revocation uses the same key row.
     * Call only within the enclosing read-write transaction; resolve again after waiting. */
    static void lockForEvidenceWrite(JdbcTemplate jdbc, UUID project, String keyId) {
        var locks = jdbc.query("""
                SELECT key_id FROM typed_mapping_trust_keys
                WHERE project_id=? AND key_id=? FOR UPDATE
                """, (rs,n) -> rs.getString(1), project, keyId);
        if (locks.size()!=1) throw new IllegalStateException("Current key unavailable");
    }

    static Optional<ExplicitMappingEvidenceSigner.KeyScope> decode(
            UUID projectId, String keyId, byte[] spki, Instant from, Instant until, Instant now) {
        if (spki == null || spki.length != 44 ||
                !Arrays.equals(PREFIX, Arrays.copyOf(spki, PREFIX.length)) ||
                from == null || until == null || now == null ||
                now.isBefore(from) || !now.isBefore(until)) return Optional.empty();
        try {
            var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
            if (!Arrays.equals(spki, key.getEncoded())) return Optional.empty();
            return Optional.of(new ExplicitMappingEvidenceSigner.KeyScope(projectId, keyId, key, from, until));
        } catch (Exception invalid) {
            return Optional.empty();
        }
    }
}
