package org.odk.platform.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Internal durable proof-of-possession evidence only. No endpoint, activation,
 * provider attestation or trusted-key writer. Callers must independently verify
 * the external ceremony and authenticate the operator before any future exposure.
 */
@Service
@RequiredArgsConstructor
public class ExplicitMappingCustodyPossessionLedger {
    private final JdbcTemplate jdbc;

    private record Proposal(ExplicitMappingCustodyPreflight.Ceremony ceremony, byte[] spki) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExplicitMappingCustodyPreflight.Challenge issue(ExplicitMappingCustodyPreflight.Ceremony expected) {
        var proposal = lockedProposal(expected);
        requireUnused(expected.requestId());
        Instant now = Instant.now();
        Integer active = jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_custody_challenges
                WHERE request_id=? AND expires_epoch_second>?
                """, Integer.class, expected.requestId(), now.getEpochSecond());
        if (active == null || active != 0) throw rejected();
        var challenge = ExplicitMappingCustodyPreflight.issue(proposal.ceremony(), now);
        if (jdbc.update("""
                INSERT INTO typed_mapping_custody_challenges
                (nonce,request_id,challenge_sha256,issued_epoch_second,expires_epoch_second)
                VALUES (?,?,?,?,?)
                """, challenge.nonce(), expected.requestId(), digest(
                    ExplicitMappingCustodyPreflight.canonicalBytes(challenge)),
                challenge.issuedAt(), challenge.expiresAt()) != 1) throw rejected();
        return challenge;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExplicitMappingCustodyPreflight.Evidence record(
            ExplicitMappingCustodyPreflight.Challenge returned, String signature) {
        if (returned == null) throw rejected();
        var proposal = lockedProposal(returned.ceremony());
        UUID request = proposal.ceremony().requestId();
        requireUnused(request);
        var rows = jdbc.query("""
                SELECT issued_epoch_second,expires_epoch_second,challenge_sha256
                FROM typed_mapping_custody_challenges WHERE nonce=? AND request_id=?
                """, (rs,n) -> new Stored(rs.getLong(1),rs.getLong(2),rs.getString(3)),
                returned.nonce(), request);
        if (rows.size()!=1) throw rejected();
        var stored = rows.get(0);
        var expected = new ExplicitMappingCustodyPreflight.Challenge(
                proposal.ceremony(), returned.nonce(), stored.issued(), stored.expires());
        if (!stored.hash().equals(digest(ExplicitMappingCustodyPreflight.canonicalBytes(expected)))) throw rejected();
        var evidence = ExplicitMappingCustodyPreflight.verify(expected, returned, proposal.spki(), signature, Instant.now());
        if (!evidence.proofOfPossession()) throw rejected();
        long now = Instant.now().getEpochSecond();
        if (now < expected.issuedAt() || now >= expected.expiresAt()) throw rejected();
        if (jdbc.update("""
                INSERT INTO typed_mapping_custody_possessions
                (request_id,nonce,signature_sha256,verified_epoch_second) VALUES (?,?,?,?)
                """, request, expected.nonce(), digest(Base64.getUrlDecoder().decode(signature)), now)!=1)
            throw rejected();
        if (Instant.now().getEpochSecond()>=expected.expiresAt()) throw rejected();
        return evidence;
    }

    /**
     * Internal attestation evidence only. Pins come from independent server
     * custody, not the enrollment or a caller-controlled external request.
     * No network call or trusted-key write occurs under the enrollment lock.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ExplicitMappingCustodyAttestation.Evidence recordAttestation(
            ExplicitMappingCustodyAttestation.Statement statement, String signature,
            byte[] verifierSpki, String verifierPin, String provider, String policy) {
        if (statement == null) throw rejected();
        var proposal = lockedProposal(statement.scope().ceremony());
        UUID request = proposal.ceremony().requestId();
        var possession = lockedPossession(proposal, request);
        var evidence = ExplicitMappingCustodyAttestation.verify(possession.scope(),statement,signature,
                verifierSpki,verifierPin,provider,policy,Instant.now(),possession.verifiedAt());
        if (!evidence.verifiedAttestationSignature()) throw rejected();
        if (!Integer.valueOf(0).equals(jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_custody_attestations WHERE request_id=?
                """, Integer.class,request))) throw rejected();
        if (jdbc.update("""
                INSERT INTO typed_mapping_custody_attestations
                (request_id,attestation_sha256,verifier_key_sha256,signature_sha256,provider_reference,
                 policy_sha256,verification_evidence_sha256,verified_epoch_second,expires_epoch_second)
                VALUES (?,?,?,?,?,?,?,?,?)
                """,request,digest(ExplicitMappingCustodyAttestation.canonicalBytes(statement)),
                verifierPin,digest(Base64.getUrlDecoder().decode(signature)),provider,policy,
                statement.verificationEvidenceSha256(),statement.verifiedAt(),statement.expiresAt())!=1)
            throw rejected();
        if (Instant.now().getEpochSecond()>=statement.expiresAt()) throw rejected();
        return evidence;
    }


    private Possession lockedPossession(Proposal proposal, UUID request) {
        var rows = jdbc.query("""
                SELECT p.nonce,c.challenge_sha256,p.signature_sha256,p.verified_epoch_second
                FROM typed_mapping_custody_possessions p
                JOIN typed_mapping_custody_challenges c ON c.nonce=p.nonce AND c.request_id=p.request_id
                WHERE p.request_id=? AND p.verified_epoch_second>=c.issued_epoch_second
                  AND p.verified_epoch_second<c.expires_epoch_second
                """, (rs,n)->new Possession(new ExplicitMappingCustodyAttestation.Scope(
                    proposal.ceremony(),rs.getString(1),rs.getString(2),rs.getString(3)),rs.getLong(4)),request);
        if (rows.size()!=1) throw rejected();
        return rows.get(0);
    }

    // Called only within the activation rehearsal transaction, after the project lock.
    // Reverify the actual signature against the currently supplied trusted pins;
    // never infer a positive result from a persisted digest alone.
    byte[] recheckAttestation(ExplicitMappingCustodyAttestation.Statement statement, String signature,
            byte[] verifierSpki, String verifierPin, String provider, String policy) {
        if (statement == null) throw rejected();
        var proposal = lockedProposal(statement.scope().ceremony());
        UUID request = proposal.ceremony().requestId();
        var possession = lockedPossession(proposal, request);
        var evidence = ExplicitMappingCustodyAttestation.verify(possession.scope(),statement,signature,
                verifierSpki,verifierPin,provider,policy,Instant.now(),possession.verifiedAt());
        if (!evidence.verifiedAttestationSignature()) throw rejected();
        if (!Integer.valueOf(1).equals(jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_custody_attestations
                WHERE request_id=? AND attestation_sha256=? AND verifier_key_sha256=?
                  AND signature_sha256=? AND provider_reference=? AND policy_sha256=?
                  AND verification_evidence_sha256=? AND verified_epoch_second=? AND expires_epoch_second=?
                """, Integer.class,request,digest(ExplicitMappingCustodyAttestation.canonicalBytes(statement)),
                verifierPin,digest(Base64.getUrlDecoder().decode(signature)),provider,policy,
                statement.verificationEvidenceSha256(),statement.verifiedAt(),statement.expiresAt())))
            throw rejected();
        return proposal.spki().clone();
    }

    private record Possession(ExplicitMappingCustodyAttestation.Scope scope,long verifiedAt) {}

    private record Stored(long issued,long expires,String hash) {}

    private void requireUnused(UUID request) {
        if (!Integer.valueOf(0).equals(jdbc.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_custody_possessions WHERE request_id=?
                """, Integer.class, request))) throw rejected();
    }

    private Proposal lockedProposal(ExplicitMappingCustodyPreflight.Ceremony expected) {
        if (expected == null) throw rejected();
        var locked = jdbc.query("""
                SELECT id FROM typed_mapping_key_enrollment_requests
                WHERE id=? AND project_id=? FOR UPDATE
                """, (rs,n)->rs.getObject(1,UUID.class), expected.requestId(), expected.projectId());
        if (locked.size()!=1) throw rejected();
        var rows = jdbc.query("""
                SELECT e.proposed_key_id,e.spki_sha256,c.commitment_sha256,c.external_bundle_sha256,e.public_key_spki
                FROM typed_mapping_key_enrollment_requests e
                JOIN typed_mapping_key_enrollment_reviews r ON r.request_id=e.id AND r.project_id=e.project_id
                JOIN typed_mapping_key_ceremony_commitments c ON c.request_id=e.id AND c.project_id=e.project_id
                JOIN projects p ON p.id=e.project_id
                WHERE e.id=? AND e.project_id=? AND p.is_active=TRUE
                  AND r.disposition='REQUIRES_OFFLINE_KEY_CEREMONY'
                  AND r.request_evidence_sha256=e.request_evidence_sha256
                  AND c.proposal_evidence_sha256=e.request_evidence_sha256
                  AND c.reviewer_evidence_sha256=r.review_evidence_sha256
                  AND c.proposal_reviewer_user_id=r.reviewer_user_id
                  AND c.observed_key_sha256=e.spki_sha256
                  AND e.requester_user_id<>r.reviewer_user_id AND e.requester_user_id<>c.witness_user_id
                  AND r.reviewer_user_id<>c.witness_user_id
                  AND NOT EXISTS (SELECT 1 FROM typed_mapping_trust_keys k WHERE k.key_id=e.proposed_key_id)
                """, (rs,n)->new Proposal(new ExplicitMappingCustodyPreflight.Ceremony(
                    expected.projectId(),expected.requestId(),rs.getString(1),rs.getString(2),
                    rs.getString(3),rs.getString(4)),rs.getBytes(5)), expected.requestId(),expected.projectId());
        if (rows.size()!=1 || !expected.equals(rows.get(0).ceremony()) ||
                !expected.keySha256().equals(digest(rows.get(0).spki()))) throw rejected();
        return rows.get(0);
    }

    private static String digest(byte[] value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value)); }
        catch (Exception e) { throw rejected(); }
    }

    private static IllegalStateException rejected() {
        return new IllegalStateException("Custody possession evidence unavailable");
    }
}
