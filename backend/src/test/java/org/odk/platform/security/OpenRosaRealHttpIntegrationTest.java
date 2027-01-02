package org.odk.platform.security;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.odk.platform.domain.AppUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * M2 synthetic loopback HTTP gate: runs the real server web stack on a random
 * port, real Basic auth, database-backed form discovery, XForm download,
 * manifest, submission HEAD, multipart POST, persistence, and duplicate retry.
 *
 * This is not an Android emulator or a physical-device test.
 * It uses only the ephemeral Spring test database and synthetic users/forms.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"odk.test.m2-real-http=true", "odk.protected-attempts.enabled=true", "odk.protected-amendments.enabled=true", "odk.attachment-journal.enabled=true", "odk.custody.rotation-rehearsal.enabled=true", "odk.custody.explicit-attempt-rehearsal.enabled=true", "odk.custody.explicit-acceptance-rehearsal.enabled=true"}
)
@org.springframework.context.annotation.Import(OpenRosaRealHttpIntegrationTest.SyntheticCompletionController.class)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenRosaRealHttpIntegrationTest {

    private static final UUID TEST_PROJECT_ID =
        UUID.fromString("00000000-0000-0000-0000-000000000099");
    private static final String TEST_FORM_XMLNS = "m2_http_form";
    private static final String TEST_FORM_VERSION = "1";
    private static final String SAMPLE_XFORM_XML = """
        <?xml version="1.0" encoding="UTF-8"?>
        <h:html xmlns:h="http://www.w3.org/1999/xhtml"
                xmlns="http://www.w3.org/2002/xforms"
                xmlns:jr="http://openrosa.org/javarosa">
          <h:head>
            <h:title>M2 Synthetic HTTP Form</h:title>
            <model>
              <instance>
                <data id="m2_http_form" version="1">
                  <meta><instanceID/></meta><name/>
                </data>
              </instance>
              <bind nodeset="/data/name" type="string"/>
              <bind nodeset="/data/meta/instanceID" type="string"/>
            </model>
          </h:head>
          <h:body>
            <input ref="/data/name"><label>Respondent name</label></input>
          </h:body>
        </h:html>
        """;

    @LocalServerPort private int port;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private org.odk.platform.security.JwtService jwtService;
    @Autowired private org.odk.platform.service.ServerOwnedMappingGrantRegistry typedGrantRegistry;
    @Autowired private org.odk.platform.service.ExplicitMappingAuthorizationContextService explicitAuthorizationContext;
    @Autowired private org.odk.platform.service.ExplicitMappingAuthorizationRegistry explicitAuthorizationRegistry;
    @Autowired private org.odk.platform.service.ExplicitMappingEvidenceRegistrationService explicitRegistration;
    @Autowired private org.odk.platform.service.ExplicitMappingConsentBoundRegistrationService v2Registration;
    @Autowired private org.odk.platform.service.ExplicitMappingConsentBoundConsumptionService v2Consumption;
    @Autowired private org.odk.platform.service.ExplicitMappingVerifiedConsentLedger verifiedConsent;
    @Autowired private org.odk.platform.service.ExplicitMappingConsumptionService explicitConsumption;
    @Autowired private org.odk.platform.service.ExplicitMappingMobileScopeService mobileScope;
    @Autowired private org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService mobileSignature;
    @Autowired private org.odk.platform.service.OpenRosaSubmissionService explicitAcceptance;
    @Autowired private SyntheticCompletionController syntheticCompletionHttp;

    // Test classpath only: no production route or configuration switch.
    @org.springframework.boot.test.context.TestComponent
    @org.springframework.web.bind.annotation.RestController
    static class SyntheticCompletionController {
        record Fixture(UUID project, UUID work,
                org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.Envelope envelope,
                org.odk.platform.service.ExplicitMappingConsumptionService.Receipt receipt,
                UUID attempt, String deliveryCommitment, java.util.Map<String,String> expected) {}
        private final java.util.concurrent.ConcurrentMap<UUID,Fixture> fixtures =
                new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.Set<UUID> delayedVerifiedResponses =
                java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final java.util.Set<UUID> delayedAcceptanceResponses =
                java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final java.util.Set<UUID> awaitingInterruptedIngress =
                java.util.concurrent.ConcurrentHashMap.newKeySet();
        @Autowired private org.odk.platform.service.OpenRosaSubmissionService acceptance;
        @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;

        // Independent image scope is registered exclusively by the disposable
        // test, not supplied by the HTTP caller. No production bean or route.
        record ImageFixture(UUID project, UUID work, UUID attempt,
                org.odk.platform.service.ExplicitNewImageTransactionFixture approval,
                java.util.concurrent.CountDownLatch committed,
                java.util.concurrent.CountDownLatch releaseResponse) {}
        private final java.util.concurrent.ConcurrentMap<UUID,ImageFixture> images =
                new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.Set<UUID> vetoedImages = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final java.util.Set<UUID> delayedImageResponses = java.util.concurrent.ConcurrentHashMap.newKeySet();

        void registerImage(ImageFixture fixture) {
            if (!TEST_PROJECT_ID.equals(fixture.project()) ||
                    images.putIfAbsent(fixture.work(),fixture)!=null)
                throw new IllegalStateException("Invalid or duplicate synthetic image fixture");
        }
        void setImageVeto(UUID work,boolean veto) {
            if (!images.containsKey(work)) throw new IllegalStateException("Missing synthetic image fixture");
            if (veto) vetoedImages.add(work); else vetoedImages.remove(work);
        }
        void removeImage(UUID work) {
            var fixture=images.remove(work);
            if(fixture!=null) fixture.releaseResponse().countDown();
            vetoedImages.remove(work);
            delayedImageResponses.remove(work);
        }

        // Actual binary multipart decoding and independent synthetic signed
        // scope verification before the genuine authenticated generic U08
        // intake. This is NOT a production explicit V2 media endpoint.
        @org.springframework.web.bind.annotation.PostMapping(
                value="/v1/projects/{project}/u06-synthetic-image-acceptance/{work}",
                consumes="multipart/form-data")
        public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> submitImage(
                @org.springframework.web.bind.annotation.PathVariable("project") UUID project,
                @org.springframework.web.bind.annotation.PathVariable("work") UUID work,
                @org.springframework.web.bind.annotation.RequestHeader("X-DataCollector-Work-Item-Id") UUID headerWork,
                @org.springframework.web.bind.annotation.RequestHeader("X-DataCollector-Attempt-Id") UUID attempt,
                @org.springframework.web.bind.annotation.RequestHeader("X-U06-Synthetic-Receipt-Id") UUID receipt,
                @org.springframework.web.bind.annotation.RequestHeader(value="X-U06-Synthetic-Delay-Image-Response",required=false)
                        String delay,
                org.springframework.web.multipart.MultipartHttpServletRequest request) {
            var denied=java.util.Map.<String,Object>of("state","BLOCKED_SYNTHETIC_IMAGE_ACCEPTANCE",
                    "canSubmit",false,"canReadHistoricalAnswers",false);
            var fixture=images.get(work);
            if (fixture==null || !fixture.project().equals(project) || !work.equals(headerWork) ||
                    !fixture.attempt().equals(attempt) || !fixture.approval().receiptId().equals(receipt) ||
                    !request.getParameterMap().isEmpty() || (delay!=null && !"once".equals(delay)))
                return org.springframework.http.ResponseEntity.status(409)
                        .cacheControl(org.springframework.http.CacheControl.noStore()).body(denied);
            // Requalify the real HTTP payload. Never pass the original mutable
            // request parts to persistence. A veto or bad body yields no write.
            try(var owned=fixture.approval().qualifyIncoming(request.getMultiFileMap(),vetoedImages.contains(work))) {
                if(owned==null || vetoedImages.contains(work))
                    return org.springframework.http.ResponseEntity.status(409)
                            .cacheControl(org.springframework.http.CacheControl.noStore()).body(denied);
                var parts=owned.parts();
                acceptance.receive(project,parts.getFirst("xml_submission_file"),parts,request);
            } catch(org.odk.platform.service.OpenRosaSubmissionService.IntakeException rejected) {
                return org.springframework.http.ResponseEntity.status(rejected.getStatus())
                        .cacheControl(org.springframework.http.CacheControl.noStore()).body(denied);
            }
            // The proxied intake transaction has committed before we signal
            // the disposable test. Hold the acknowledgement until the HTTP
            // client cancels it, rather than depending on a short timeout.
            if ("once".equals(delay) && delayedImageResponses.add(work)) {
                fixture.committed().countDown();
                try {
                    if (!fixture.releaseResponse().await(30,java.util.concurrent.TimeUnit.SECONDS))
                        throw new IllegalStateException("Synthetic image acknowledgement barrier expired");
                } catch(InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Synthetic image acknowledgement interrupted");
                }
            }
            return org.springframework.http.ResponseEntity.ok()
                    .cacheControl(org.springframework.http.CacheControl.noStore())
                    .body(java.util.Map.<String,Object>of("state","SYNTHETIC_GENERIC_MEDIA_ACCEPTED_NO_V2_AUTHORITY",
                            "canSubmit",false,"canReadHistoricalAnswers",false));
        }

        // Disposable synthetic fixture only. No production controller or commit
        // switch exists. Resolve all authorization material from the registered
        // fixture, not from the multipart body or caller-supplied envelope.
        @org.springframework.web.bind.annotation.PostMapping(
                value="/v1/projects/{project}/u06-synthetic-acceptance/{work}",
                consumes="multipart/form-data")
        public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> submit(
                @org.springframework.web.bind.annotation.PathVariable("project") UUID project,
                @org.springframework.web.bind.annotation.PathVariable("work") UUID work,
                @org.springframework.web.bind.annotation.RequestHeader("X-DataCollector-Attempt-Id") UUID attempt,
                @org.springframework.web.bind.annotation.RequestHeader("X-U06-Synthetic-Receipt-Id") UUID receipt,
                @org.springframework.web.bind.annotation.RequestHeader(value="X-U06-Synthetic-Delay-Acceptance", required=false)
                        String delayAcceptance,
                org.springframework.web.multipart.MultipartHttpServletRequest request) {
            var fixture = fixtures.get(work);
            var denied = java.util.Map.<String,Object>of("state","BLOCKED_SYNTHETIC_ACCEPTANCE",
                    "canSubmit",false,"canReadHistoricalAnswers",false);
            var parts = request.getMultiFileMap();
            if (fixture==null || !fixture.project().equals(project) ||
                    awaitingInterruptedIngress.contains(work) ||
                    !fixture.attempt().equals(attempt) || !fixture.receipt().receiptId().equals(receipt) ||
                    !request.getParameterMap().isEmpty() ||
                    parts.size()!=1 || parts.get("xml_submission_file")==null ||
                    parts.get("xml_submission_file").size()!=1)
                return org.springframework.http.ResponseEntity.status(409)
                        .cacheControl(org.springframework.http.CacheControl.noStore()).body(denied);
            var transaction = new org.springframework.transaction.support.TransactionTemplate(transactions);
            transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
            var result = transaction.execute(tx -> {
                var target = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(acceptance);
                org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence evidence =
                        org.springframework.test.util.ReflectionTestUtils.invokeMethod(target,
                                "exerciseExplicitAcceptanceInTransaction",project,work,fixture.envelope(),
                                fixture.receipt(),attempt,fixture.deliveryCommitment(),parts);
                if (evidence==null || !"MOBILE_V2_AMENDMENT_PERSISTENCE_VERIFIED_NO_AUTHORITY".equals(evidence.state())
                        || evidence.canSubmit() || evidence.canReadHistoricalAnswers()) {
                    tx.setRollbackOnly();
                    return false;
                }
                return true;
            });
            if (!Boolean.TRUE.equals(result))
                return org.springframework.http.ResponseEntity.status(409)
                        .cacheControl(org.springframework.http.CacheControl.noStore()).body(denied);
            // TransactionTemplate has returned: persistence is already
            // committed. Delay only the successful synthetic acknowledgement.
            if ("once".equals(delayAcceptance) && delayedAcceptanceResponses.add(work)) {
                try { Thread.sleep(25_000); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Synthetic acceptance delay interrupted");
                }
            }
            return org.springframework.http.ResponseEntity.ok()
                    .cacheControl(org.springframework.http.CacheControl.noStore())
                    .body(java.util.Map.<String,Object>of(
                            "state","MOBILE_V2_AMENDMENT_PERSISTENCE_VERIFIED_NO_AUTHORITY",
                            "canSubmit",false,"canReadHistoricalAnswers",false));
        }
        boolean verifiedResponseWasDelayed(UUID work) { return delayedVerifiedResponses.contains(work); }
        void register(Fixture fixture) {
            if (fixtures.putIfAbsent(fixture.work(),fixture)!=null)
                throw new IllegalStateException("Duplicate synthetic fixture");
        }
        boolean acceptanceResponseWasDelayed(UUID work) { return delayedAcceptanceResponses.contains(work); }
        void armInterruptedIngress(UUID work) {
            if (!fixtures.containsKey(work) || !awaitingInterruptedIngress.add(work))
                throw new IllegalStateException("Synthetic ingress barrier could not be armed");
        }
        void releaseInterruptedIngress(UUID work) {
            if (!awaitingInterruptedIngress.remove(work))
                throw new IllegalStateException("Synthetic ingress barrier was not armed");
        }
        void remove(UUID work) {
            fixtures.remove(work);
            delayedVerifiedResponses.remove(work);
            delayedAcceptanceResponses.remove(work);
            awaitingInterruptedIngress.remove(work);
        }
        @org.springframework.web.bind.annotation.PostMapping(
                "/v1/projects/{project}/u06-synthetic-completion/{work}")
        public org.springframework.http.ResponseEntity<java.util.Map<String,Object>> inspect(
                @org.springframework.web.bind.annotation.PathVariable("project") UUID project,
                @org.springframework.web.bind.annotation.PathVariable("work") UUID work,
                @org.springframework.web.bind.annotation.RequestBody java.util.Map<String,String> request,
                @org.springframework.web.bind.annotation.RequestHeader(value="X-U06-Synthetic-Delay-Response", required=false)
                        String delayResponse) {
            var fixture = fixtures.get(work);
            var response = java.util.Map.<String,Object>of("state","BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",
                    "canSubmit",false,"canReadHistoricalAnswers",false);
            if (fixture==null || !fixture.project().equals(project) || !fixture.expected().equals(request))
                return org.springframework.http.ResponseEntity.status(409)
                        .cacheControl(org.springframework.http.CacheControl.noStore()).body(response);
            var result = acceptance.recoverExplicitCompletionV2(project,work,fixture.envelope(),
                    fixture.receipt(),fixture.attempt());
            // Only the disposable bridge can request one delayed positive
            // response. The recovery transaction has already completed.
            if ("once".equals(delayResponse) &&
                    System.getProperty("u06.synthetic.device.bridge")!=null &&
                    "MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY".equals(result.state()) &&
                    delayedVerifiedResponses.add(work)) {
                try { Thread.sleep(25_000); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Synthetic delay interrupted");
                }
            }
            return org.springframework.http.ResponseEntity
                    .status("MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY".equals(result.state())?200:409)
                    .cacheControl(org.springframework.http.CacheControl.noStore())
                    .body(java.util.Map.<String,Object>of("state",result.state(),"canSubmit",false,
                            "canReadHistoricalAnswers",false));
        }
    }

    @Autowired private org.odk.platform.service.ExplicitMappingCustodyPossessionLedger custodyPossession;
    @Autowired private org.odk.platform.service.ExplicitMappingTrustActivationRehearsal activationRehearsal;
    @Autowired private org.springframework.security.core.userdetails.UserDetailsService userDetailsService;
    private HttpClient client;
    private String authorization;
    private String projectBase;

    @BeforeAll
    void setup() {
        ensureOpenRosaFixture();
        client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        authorization = "Basic " + Base64.getEncoder().encodeToString(
            "m2_synthetic_appuser:synthetic-password-test-only".getBytes(StandardCharsets.UTF_8)
        );
        projectBase = "http://127.0.0.1:" + port + "/v1/projects/" + TEST_PROJECT_ID;
    }

    /**
     * Creates the real database state required by the OpenRosa endpoints.
     *
     * The integration test must not depend on hidden seed data. Authentication,
     * project context, published-form lookup and app-user form authorization all
     * continue through the production filter/services/repositories.
     */
    private void ensureOpenRosaFixture() {
        UUID ownerId = ensureFixtureOwner();
        UUID appUserId = ensureAppUser("m2_synthetic_appuser", "synthetic-password-test-only");
        ensureProject(ownerId);
        UUID formId = ensurePublishedForm(ownerId);
        ensureAppUserAssignment(appUserId, ownerId, formId);
    }

    private UUID ensureFixtureOwner() {
        String username = "m2_synthetic_owner";
        List<UUID> existingIds = jdbcTemplate.query(
                "SELECT id FROM users WHERE username = ?",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                username);

        String encodedPassword = passwordEncoder.encode("fixture-owner-password");

        if (!existingIds.isEmpty()) {
            UUID ownerId = existingIds.get(0);
            jdbcTemplate.update(
                    """
                    UPDATE users
                    SET password_hash = ?,
                        email = ?,
                        is_active = true,
                        is_verified = true,
                        failed_login_attempts = 0,
                        locked_until = NULL,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """,
                    encodedPassword,
                    "m2-owner@example.test",
                    ownerId);
            return ownerId;
        }

        UUID ownerId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO users (
                    id, username, email, password_hash,
                    first_name, last_name, is_active, is_verified,
                    failed_login_attempts, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, 'OpenRosa', 'Fixture Owner',
                        true, true, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                ownerId,
                username,
                "m2-owner@example.test",
                encodedPassword);

        return ownerId;
    }

    private UUID ensureAppUser(String username, String rawPassword) {
        List<UUID> existingIds = jdbcTemplate.query(
                "SELECT id FROM app_users WHERE username = ?",
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                username);

        String encodedPassword = passwordEncoder.encode(rawPassword);

        if (!existingIds.isEmpty()) {
            UUID appUserId = existingIds.get(0);
            jdbcTemplate.update(
                    """
                    UPDATE app_users
                    SET password_hash = ?,
                        email = ?,
                        full_name = ?,
                        is_active = true,
                        is_verified = true,
                        failed_login_attempts = 0,
                        locked_until = NULL,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """,
                    encodedPassword,
                    username + "@example.test",
                    "OpenRosa App User",
                    appUserId);
            return appUserId;
        }

        UUID appUserId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO app_users (
                    id, username, email, password_hash, full_name,
                    is_active, is_verified, failed_login_attempts,
                    created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, true, true, 0,
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                appUserId,
                username,
                username + "@example.test",
                encodedPassword,
                "OpenRosa App User");

        return appUserId;
    }

    private void ensureProject(UUID ownerId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM projects WHERE id = ?",
                Integer.class,
                TEST_PROJECT_ID);

        if (count != null && count > 0) {
            jdbcTemplate.update(
                    """
                    UPDATE projects
                    SET name = 'M2 Synthetic OpenRosa Project',
                        is_active = true,
                        owner_id = ?,
                        created_by_id = ?,
                        updated_by_id = ?,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """,
                    ownerId,
                    ownerId,
                    ownerId,
                    TEST_PROJECT_ID);
            return;
        }

        jdbcTemplate.update(
                """
                INSERT INTO projects (
                    id, name, description, is_active,
                    owner_id, created_by_id, updated_by_id,
                    settings, metadata, created_at, updated_at
                )
                VALUES (?, 'M2 Synthetic OpenRosa Project',
                        'Deterministic fixture for Basic Auth integration tests',
                        true, ?, ?, ?, '{}', '{}',
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                TEST_PROJECT_ID,
                ownerId,
                ownerId,
                ownerId);
    }

    private UUID ensurePublishedForm(UUID ownerId) {
        List<UUID> formIds = jdbcTemplate.query(
                """
                SELECT id
                FROM xforms
                WHERE project_id = ? AND xmlns = ?
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                TEST_PROJECT_ID,
                TEST_FORM_XMLNS);

        UUID formId;
        if (formIds.isEmpty()) {
            formId = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    INSERT INTO xforms (
                        id, title, description, xmlns, version, xml_content,
                        is_published, is_active, is_encrypted,
                        settings, metadata, published_at,
                        project_id, created_by_id, updated_by_id, published_by_id,
                        created_at, updated_at
                    )
                    VALUES (?, 'Sample Form',
                            'M2 HTTP integration fixture',
                            ?, ?, ?, true, true, false,
                            '{}', '{}', CURRENT_TIMESTAMP,
                            ?, ?, ?, ?,
                            CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """,
                    formId,
                    TEST_FORM_XMLNS,
                    TEST_FORM_VERSION,
                    SAMPLE_XFORM_XML,
                    TEST_PROJECT_ID,
                    ownerId,
                    ownerId,
                    ownerId);
        } else {
            formId = formIds.get(0);
            jdbcTemplate.update(
                    """
                    UPDATE xforms
                    SET title = 'Sample Form',
                        version = ?,
                        xml_content = ?,
                        is_published = true,
                        is_active = true,
                        published_at = CURRENT_TIMESTAMP,
                        created_by_id = ?,
                        updated_by_id = ?,
                        published_by_id = ?,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """,
                    TEST_FORM_VERSION,
                    SAMPLE_XFORM_XML,
                    ownerId,
                    ownerId,
                    ownerId,
                    formId);
        }

        // The repository's "latest" queries rely on is_latest.
        jdbcTemplate.update(
                "UPDATE form_versions SET is_latest = false WHERE form_id = ?",
                formId);

        List<UUID> versionIds = jdbcTemplate.query(
                """
                SELECT id
                FROM form_versions
                WHERE form_id = ? AND version = ?
                """,
                (rs, rowNum) -> rs.getObject("id", UUID.class),
                formId,
                TEST_FORM_VERSION);

        UUID versionId;
        if (versionIds.isEmpty()) {
            versionId = UUID.randomUUID();
            jdbcTemplate.update(
                    """
                    INSERT INTO form_versions (
                        id, form_id, version, xml_content, xmlns,
                        status, is_published, is_latest,
                        settings, metadata, published_at,
                        published_by, created_by, created_by_id, published_by_id,
                        created_at, updated_at
                    )
                    VALUES (?, ?, ?, ?, ?,
                            'PUBLISHED', true, true,
                            '{}', '{}', CURRENT_TIMESTAMP,
                            ?, ?, ?, ?,
                            CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """,
                    versionId,
                    formId,
                    TEST_FORM_VERSION,
                    SAMPLE_XFORM_XML,
                    TEST_FORM_XMLNS,
                    ownerId,
                    ownerId,
                    ownerId,
                    ownerId);
        } else {
            versionId = versionIds.get(0);
            jdbcTemplate.update(
                    """
                    UPDATE form_versions
                    SET xml_content = ?,
                        xmlns = ?,
                        status = 'PUBLISHED',
                        is_published = true,
                        is_latest = true,
                        published_at = CURRENT_TIMESTAMP,
                        published_by = ?,
                        published_by_id = ?,
                        updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """,
                    SAMPLE_XFORM_XML,
                    TEST_FORM_XMLNS,
                    ownerId,
                    ownerId,
                    versionId);
        }

        jdbcTemplate.update(
                """
                UPDATE xforms
                SET current_version_id = ?,
                    is_published = true,
                    published_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """,
                versionId,
                formId);

        return formId;
    }

    private void ensureAppUserAssignment(UUID appUserId, UUID ownerId, UUID formId) {
        jdbcTemplate.update(
                "DELETE FROM app_user_projects WHERE app_user_id = ? AND project_id = ?",
                appUserId,
                TEST_PROJECT_ID);

        jdbcTemplate.update(
                """
                INSERT INTO app_user_projects (
                    id, app_user_id, project_id, form_id,
                    assigned_by, status, metadata,
                    assigned_at, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', '{}',
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,
                UUID.randomUUID(),
                appUserId,
                TEST_PROJECT_ID,
                formId,
                ownerId);
    }


    private HttpResponse<String> send(String method, URI uri, boolean withAuth, String body, String contentType) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20));
        if (withAuth) request.header("Authorization", authorization);
        request.header("User-Agent", "ODK Collect v2026.4.0 (M2 synthetic HTTP contract)");
        if ("POST".equals(method)) {
            request.header("Content-Type", contentType);
            request.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else if ("HEAD".equals(method)) {
            request.method("HEAD", HttpRequest.BodyPublishers.noBody());
        } else {
            request.GET();
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI localUri(String absoluteUrl) {
        URI uri = URI.create(absoluteUrl);
        assertEquals(port, uri.getPort(), "Generated URL must use the disposable local test server");
        assertTrue(List.of("127.0.0.1", "localhost").contains(uri.getHost()),
            "No test request may follow a form-list URL to an external host");
        assertEquals("http", uri.getScheme());
        return uri;
    }

    private String xmlValue(String content, String tag) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var doc = factory.newDocumentBuilder().parse(
            new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        var node = doc.getElementsByTagName(tag).item(0);
        assertNotNull(node, "Missing OpenRosa XML tag: " + tag);
        return node.getTextContent();
    }

    @Test
    void realHttpDiscoveryDownloadSubmissionAndDuplicateRetry() throws Exception {
        URI listUrl = localUri(projectBase + "/formList?deviceID=android%3Am2-synthetic");
        var unauthorized = send("GET", listUrl, false, null, null);
        assertEquals(401, unauthorized.statusCode(), "Unauthenticated form list must challenge");

        var list = send("GET", listUrl, true, null, null);
        assertEquals(200, list.statusCode(), list.body());
        assertEquals("1.0", list.headers().firstValue("X-OpenRosa-Version").orElse(""));
        assertEquals(TEST_FORM_XMLNS, xmlValue(list.body(), "formID"));
        assertEquals(TEST_FORM_VERSION, xmlValue(list.body(), "version"));

        String downloadUrl = xmlValue(list.body(), "downloadUrl");
        String manifestUrl = xmlValue(list.body(), "manifestUrl");
        var download = send("GET", localUri(downloadUrl), true, null, null);
        assertEquals(200, download.statusCode(), download.body());
        assertTrue(download.body().contains("m2_http_form"));

        // Verify the downloaded XForm bytes match form-list hash for cache correctness.
        byte[] bytes = download.body().getBytes(StandardCharsets.UTF_8);
        String hex = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        assertEquals("md5:" + hex, xmlValue(list.body(), "hash"));

        var manifest = send("GET", localUri(manifestUrl), true, null, null);
        assertEquals(200, manifest.statusCode(), manifest.body());
        assertTrue(manifest.body().contains("<manifest"));

        URI submissionUrl = localUri(projectBase + "/submission?deviceID=android%3Am2-synthetic");
        var head = send("HEAD", submissionUrl, true, null, null);
        assertEquals(204, head.statusCode());
        assertEquals("104857600", head.headers()
            .firstValue("X-OpenRosa-Accept-Content-Length").orElse(""));

        String instanceId = "uuid:" + UUID.randomUUID();
        String xml = "<data id=\"m2_http_form\" version=\"1\">"
            + "<meta><instanceID>" + instanceId + "</instanceID></meta>"
            + "<name>M2 Synthetic Respondent</name></data>";
        String boundary = "m2SyntheticBoundary";
        String multipart = "--" + boundary + "\r\n"
            + "Content-Disposition: form-data; name=\"xml_submission_file\"; filename=\"submission.xml\"\r\n"
            + "Content-Type: text/xml\r\n\r\n"
            + xml + "\r\n--" + boundary + "--\r\n";

        var first = send("POST", submissionUrl, true, multipart,
            "multipart/form-data; boundary=" + boundary);
        assertEquals(201, first.statusCode(), first.body());
        assertEquals(instanceId, xmlValue(first.body(), "instanceID"));

        Integer records = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM submissions WHERE instance_id = ?", Integer.class, instanceId);
        assertEquals(1, records);

        var retry = send("POST", submissionUrl, true, multipart,
            "multipart/form-data; boundary=" + boundary);
        assertEquals(409, retry.statusCode(), "Retry must reject duplicate instance ID");
        Integer afterRetry = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM submissions WHERE instance_id = ?", Integer.class, instanceId);
        assertEquals(1, afterRetry, "Retry must not insert a second submission");
    }

    private UUID m3VersionTwo() {
        UUID formId = jdbcTemplate.queryForObject(
            "SELECT id FROM xforms WHERE project_id = ? AND xmlns = ?",
            UUID.class, TEST_PROJECT_ID, TEST_FORM_XMLNS);
        List<UUID> present = jdbcTemplate.query(
            "SELECT id FROM form_versions WHERE form_id = ? AND version = '2'",
            (rs, row) -> rs.getObject("id", UUID.class), formId);
        if (!present.isEmpty()) return present.get(0);
        UUID id = UUID.randomUUID();
        UUID owner = ensureFixtureOwner();
        String xml = SAMPLE_XFORM_XML
            .replace("version=\"1\"", "version=\"2\"")
            .replace("<meta><instanceID/></meta><name/>",
                    "<meta><instanceID/><deprecatedID/></meta><name/><followUpNote/>")
            // The native package validator requires an explicitly typed blank
            // instanceID/deprecatedID and typed optional scalar leaves. These
            // are protocol fields, not authorized historical mapping rules.
            .replace("</model>",
                    "<bind nodeset=\"/data/meta/deprecatedID\" type=\"string\"/>"
                    + "<bind nodeset=\"/data/followUpNote\" type=\"string\"/></model>")
            .replace("</h:body>",
                    "<input ref=\"/data/followUpNote\"><label>Visit notes</label></input></h:body>");
        jdbcTemplate.update("""
                INSERT INTO form_versions
                (id, form_id, version, xml_content, xmlns,
                 status, is_published, is_latest, settings, metadata,
                 published_at, published_by, created_by, created_by_id,
                 published_by_id, created_at, updated_at)
                VALUES (?, ?, '2', ?, ?,
                 'PUBLISHED', true, false, '{}', '{}',
                 CURRENT_TIMESTAMP, ?, ?, ?, ?,
                 CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, formId, xml, TEST_FORM_XMLNS, owner, owner, owner, owner);
        return id;
    }

    private String m3Xml(String version, String instanceId, String deprecatedId, String name) {
        String meta = "<meta><instanceID>" + instanceId + "</instanceID>"
            + (deprecatedId == null ? "" : "<deprecatedID>" + deprecatedId + "</deprecatedID>")
            + "</meta>";
        return "<data id=\"m2_http_form\" version=\"" + version + "\">"
            + meta + "<name>" + name + "</name>"
            + ("2".equals(version) ? "<followUpNote>synthetic note</followUpNote>" : "")
            + "</data>";
    }

    private String multipartM3(String xml) {
        return "--m3Boundary\r\nContent-Disposition: form-data; "
                + "name=\"xml_submission_file\"; filename=\"record.xml\"\r\n"
                + "Content-Type: text/xml\r\n\r\n" + xml
                + "\r\n--m3Boundary--\r\n";
    }

    /** Binary-safe exact multipart; the image is never converted through a String. */
    private static byte[] syntheticImageMultipart(String boundary,String xml,String filename,
            String mime,byte[] image,boolean duplicate) {
        var body=new java.io.ByteArrayOutputStream();
        java.util.function.Consumer<String> text=value->body.writeBytes(value.getBytes(StandardCharsets.UTF_8));
        text.accept("--"+boundary+"\r\nContent-Disposition: form-data; name=\"xml_submission_file\"; filename=\"submission.xml\"\r\n"
                +"Content-Type: text/xml\r\n\r\n");
        body.writeBytes(xml.getBytes(StandardCharsets.UTF_8));
        for(int i=0;i<(duplicate?2:1);i++) {
            text.accept("\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\""+filename+"\"; filename=\""
                    +filename+"\"\r\nContent-Type: "+mime+"\r\n\r\n");
            body.writeBytes(image);
        }
        text.accept("\r\n--"+boundary+"--\r\n");
        return body.toByteArray();
    }

    private HttpResponse<String> sendM3(String method, String url, String body, String workId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(localUri(url))
            .timeout(Duration.ofSeconds(20))
            .header("Authorization", authorization);
        if (workId != null) request.header("X-DataCollector-Work-Item-Id", workId);
        if ("POST".equals(method)) {
            boolean multipart = url.contains("/submission");
            request.header("Content-Type",
                multipart ? "multipart/form-data; boundary=m3Boundary" : "application/json");
            request.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            request.GET();
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private String m3CreateWork(UUID source, UUID targetVersion, String kind,
                                String visitKey, String requestId) {
        return "{\"sourceSubmissionId\":\"" + source + "\","
            + "\"targetFormVersionId\":\"" + targetVersion + "\","
            + "\"workType\":\"" + kind + "\","
            + "\"clientRequestId\":\"" + requestId + "\","
            + "\"visitKey\":" + (visitKey == null ? "null" : "\"" + visitKey + "\"") + "}";
    }

    @Autowired private org.odk.platform.service.SubmissionAttachmentJournal attachmentJournal;
    @Autowired private org.odk.platform.service.SubmissionAttachmentService attachmentStoreForJournal;
    @Autowired private org.odk.platform.repository.SubmissionRepository submissionRepositoryForJournal;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
    @org.springframework.beans.factory.annotation.Value("${odk.storage.submissions-root:uploads/submissions}")
    private String journalStorageRoot;

    @Test
    void u08AttachmentJournalReconcilesRollbackAbandonmentAndCommittedPayload() throws Exception {
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        var root = java.nio.file.Path.of(journalStorageRoot).toAbsolutePath().normalize();
        var namespace = jdbcTemplate.queryForObject(
                "SELECT namespace FROM attachment_journal_identity WHERE id=1", UUID.class);
        var submission = UUID.randomUUID();
        var file = UUID.randomUUID();
        var directory = root.resolve(submission.toString());
        var journalDir = root.resolve(".attachment-journal").resolve(namespace.toString());
        java.nio.file.Files.createDirectories(directory);
        java.nio.file.Files.createDirectories(journalDir);
        var abandoned = directory.resolve("u08-" + namespace + "-" + file + ".media");
        var marker = journalDir.resolve(submission + "_" + file + ".pending");
        var legacy = directory.resolve("legacy-photo.jpg");
        java.nio.file.Files.write(legacy, new byte[] {7, 8, 9});
        // Simulate the durable state left by a process that died after writing
        // bytes but before committing attachment metadata. No callback ran.
        java.nio.file.Files.createFile(marker);
        java.nio.file.Files.write(abandoned, new byte[] {1, 2, 3});
        assertTrue(attachmentJournal.recoverOnce() >= 1);
        assertFalse(java.nio.file.Files.exists(abandoned));
        assertFalse(java.nio.file.Files.exists(marker));
        assertArrayEquals(new byte[] {7, 8, 9}, java.nio.file.Files.readAllBytes(legacy));

        var rolledBack = new java.util.concurrent.atomic.AtomicReference<
                org.odk.platform.service.SubmissionAttachmentJournal.Pending>();
        tx.executeWithoutResult(status -> {
            try {
                var pending = attachmentJournal.begin(submission);
                rolledBack.set(pending);
                java.nio.file.Files.write(pending.target(), new byte[] {4, 5});
                attachmentJournal.forcePayload(pending.target());
                assertTrue(java.nio.file.Files.exists(pending.marker()));
                status.setRollbackOnly();
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        });
        assertFalse(java.nio.file.Files.exists(rolledBack.get().target()));
        assertFalse(java.nio.file.Files.exists(rolledBack.get().marker()));

        // Use an actual committed source and exact persisted attachment row;
        // recreate only the marker to model lost post-commit callback.
        String instance = "uuid:" + UUID.randomUUID();
        String xml = m3Xml("1", instance, null, "U08 attachment journal fixture");
        assertEquals(201, sendM3("POST", projectBase + "/submission", multipartM3(xml), null).statusCode());
        UUID committedId = jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?",
                UUID.class, instance);
        byte[] bytes = new byte[] {11, 22, 33};
        var accepted = tx.execute(status -> {
            try {
                var pending = attachmentJournal.begin(committedId);
                java.nio.file.Files.write(pending.target(), bytes);
                attachmentJournal.forcePayload(pending.target());
                jdbcTemplate.update("""
                        INSERT INTO submission_attachments(id,submission_id,file_name,content_type,file_size,
                            storage_path,storage_driver,content_hash,created_at)
                        VALUES (?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP)
                        """, UUID.randomUUID(), committedId, "journal-test.jpg", "image/jpeg", bytes.length,
                        pending.target().toString(), "local",
                        java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
                return pending;
            } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        });
        assertNotNull(accepted);
        assertFalse(java.nio.file.Files.exists(accepted.marker()));
        assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(accepted.target()));
        // Exercise the actual managed AttachmentService, not only the journal
        // and direct SQL. Synthetic frozen-vector PNG; no explicit media grant
        // or production intake is implied. A forced outer rollback must remove
        // both newly written payload and metadata, preserving the prior commit.
        byte[] png=Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=");
        String pngName="protected-eabf34e7eeda7903bdbc7ba167526728bb4a0727539079f39df1bb7c01b8ce53.png";
        var rolledMedia=new java.util.concurrent.atomic.AtomicReference<java.nio.file.Path>();
        var rolledAttachment=new java.util.concurrent.atomic.AtomicReference<UUID>();
        tx.executeWithoutResult(status -> {
            try {
                var existing=submissionRepositoryForJournal.findById(committedId).orElseThrow();
                var media=new org.springframework.mock.web.MockMultipartFile(pngName,pngName,"image/png",png);
                var stored=attachmentStoreForJournal.store(existing,media,xml);
                rolledMedia.set(java.nio.file.Path.of(stored.getStoragePath()));
                rolledAttachment.set(stored.getId());
                assertTrue(java.nio.file.Files.isRegularFile(rolledMedia.get()));
                assertArrayEquals(png,java.nio.file.Files.readAllBytes(rolledMedia.get()));
                assertEquals("886eca293713dd0dc77ee8c492c64e81359f6e0286b79d5f6df20c506466d1e2",stored.getContentHash());
                assertEquals(1,jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM submission_attachments WHERE id=?",Integer.class,stored.getId()));
                status.setRollbackOnly();
            } catch(java.io.IOException failed) { throw new java.io.UncheckedIOException(failed); }
        });
        assertNotNull(rolledMedia.get());
        assertNotNull(rolledAttachment.get());
        assertFalse(java.nio.file.Files.exists(rolledMedia.get()));
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM submission_attachments WHERE id=?",Integer.class,rolledAttachment.get()));
        assertArrayEquals(bytes,java.nio.file.Files.readAllBytes(accepted.target()));
        java.nio.file.Files.createFile(accepted.marker());
        assertTrue(attachmentJournal.recoverOnce() >= 1);
        assertFalse(java.nio.file.Files.exists(accepted.marker()));
        assertArrayEquals(bytes, java.nio.file.Files.readAllBytes(accepted.target()));

        // Committed content mismatch is not permission to delete or repair.
        java.nio.file.Files.createFile(accepted.marker());
        java.nio.file.Files.write(accepted.target(), new byte[] {99});
        try {
            attachmentJournal.recoverOnce();
            assertTrue(java.nio.file.Files.exists(accepted.marker()));
            assertArrayEquals(new byte[] {99}, java.nio.file.Files.readAllBytes(accepted.target()));
        } finally {
            java.nio.file.Files.write(accepted.target(), bytes);
        }
        attachmentJournal.recoverOnce();
        assertFalse(java.nio.file.Files.exists(accepted.marker()));
        java.nio.file.Files.delete(legacy);
    }

    /**
     * Synthetic image-candidate qualification through the real generic
     * protected U08 intake, not operational explicit V2 media authority.
     * No test-only endpoint or production switch is introduced.
     */
    @Test
    void u06QualifiedNewImageSnapshotExercisesProtectedTransactionAndReplay() throws Exception {
        UUID target=UUID.randomUUID();
        UUID owner=ensureFixtureOwner();
        UUID form=jdbcTemplate.queryForObject(
                "SELECT id FROM xforms WHERE project_id=? AND xmlns=?",UUID.class,TEST_PROJECT_ID,TEST_FORM_XMLNS);
        var targetXml=org.odk.platform.service.ExplicitNewImageTransactionFixture.TARGET;
        jdbcTemplate.update("""
                INSERT INTO form_versions
                (id, form_id, version, xml_content, xmlns,
                 status, is_published, is_latest, settings, metadata,
                 published_at, published_by, created_by, created_by_id,
                 published_by_id, created_at, updated_at)
                VALUES (?, ?, '3', ?, ?,
                 'PUBLISHED', true, false, '{}', '{}',
                 CURRENT_TIMESTAMP, ?, ?, ?, ?,
                 CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """,target,form,targetXml,TEST_FORM_XMLNS,owner,owner,owner,owner);
        String sourceInstance="uuid:"+UUID.randomUUID();
        String sourceXml=m3Xml("1",sourceInstance,null,
                org.odk.platform.service.ExplicitNewImageTransactionFixture.VALUE);
        assertEquals(201,sendM3("POST",projectBase+"/submission",multipartM3(sourceXml),null).statusCode());
        UUID source=jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?",UUID.class,sourceInstance);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var created=sendM3("POST",projectBase+"/record-work-items",
                m3CreateWork(source,target,"AMENDMENT",null,"u06-media-"+UUID.randomUUID()),null);
        assertEquals(201,created.statusCode(),created.body());
        UUID work=UUID.fromString(mapper.readTree(created.body()).get("id").asText());
        String instance="uuid:"+UUID.randomUUID();
        String reserveUrl=projectBase+"/record-work-items/"+work+"/protected-attempt";
        UUID requestId=UUID.randomUUID();
        var reserved=sendM3("POST",reserveUrl,mapper.writeValueAsString(java.util.Map.of(
                "clientRequestId",requestId,"instanceId",instance)),null);
        assertEquals(200,reserved.statusCode(),reserved.body());
        var view=mapper.readTree(reserved.body());
        UUID actor=UUID.fromString(view.get("actorId").asText());
        UUID attempt=UUID.fromString(view.get("attemptId").asText());
        assertEquals(requestId.toString(),view.get("clientRequestId").asText());
        var fixture=new org.odk.platform.service.ExplicitNewImageTransactionFixture(TEST_PROJECT_ID,
                actor,work,source,target,attempt,sourceInstance,instance);
        String statusUrl=reserveUrl+"/"+attempt;
        assertEquals(200,sendM3("POST",statusUrl+"/commitment",mapper.writeValueAsString(
                java.util.Map.of("wireSha256",fixture.wireSha256())),null).statusCode());
        assertNull(fixture.open(true)); // independent late veto cannot yield writable bytes
        assertEquals("BOUND_EXACT_CONTENT_ADMISSIBLE",
                mapper.readTree(sendM3("GET",statusUrl,null,null).body()).get("state").asText());

        // Hold a pre-dispatch candidate pin derived from an independently
        // qualified snapshot and the exact reserved form/request identifiers.
        org.odk.platform.service.ExplicitNewImageTransactionFixture.CompletionPin pin;
        try(var owned=fixture.open(false)){
            assertNotNull(owned);
            pin=owned.pin(form,requestId);
        }
        java.util.function.Function<String,org.odk.platform.service.RecordWorkService.AttemptStatus> statusOf=body->{
            try{return mapper.readValue(body,org.odk.platform.service.RecordWorkService.AttemptStatus.class);}
            catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
        };
        assertNull(pin.reconcile(statusOf.apply(sendM3("GET",statusUrl,null,null).body())));

        var request=new org.springframework.mock.web.MockHttpServletRequest("POST","/submission");
        request.addHeader("X-DataCollector-Work-Item-Id",work.toString());
        request.addHeader("X-DataCollector-Attempt-Id",attempt.toString());
        var tx=new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        record Stored(UUID child,java.nio.file.Path file){}
        java.util.function.Function<Boolean,Stored> persist=rollback->tx.execute(transaction->{
            try(var snapshot=fixture.open(false)) {
                assertNotNull(snapshot);
                var parts=snapshot.parts();
                var receipt=explicitAcceptance.receive(TEST_PROJECT_ID,parts.getFirst("xml_submission_file"),parts,request);
                UUID child=receipt.submission().getId();
                assertTrue(receipt.replacement());
                assertEquals(instance,receipt.instanceId());
                var path=java.nio.file.Path.of(jdbcTemplate.queryForObject(
                        "SELECT storage_path FROM submission_attachments WHERE submission_id=? AND file_name=?",
                        String.class,child,fixture.filename()));
                assertArrayEquals(fixture.image(),java.nio.file.Files.readAllBytes(path));
                assertEquals(fixture.imageSha256(),jdbcTemplate.queryForObject(
                        "SELECT content_hash FROM submission_attachments WHERE submission_id=?",String.class,child));
                assertEquals(1,jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM submission_attachments a JOIN submission_answers s ON s.id=a.answer_id
                        WHERE a.submission_id=? AND s.submission_id=? AND s.value_text=?
                        """,Integer.class,child,child,fixture.filename()));
                assertEquals(fixture.xml(),jdbcTemplate.queryForObject(
                        "SELECT xml_content FROM submissions WHERE id=?",String.class,child));
                assertEquals(child,jdbcTemplate.queryForObject(
                        "SELECT accepted_submission_id FROM protected_submission_attempts WHERE attempt_id=?",UUID.class,attempt));
                if(rollback)transaction.setRollbackOnly();
                return new Stored(child,path);
            } catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
        });
        var abandoned=withMobileAuthentication(authorization,()->persist.apply(true));
        assertFalse(java.nio.file.Files.exists(abandoned.file()));
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM submission_attachments WHERE submission_id=?",Integer.class,abandoned.child()));
        assertEquals(0,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,instance));
        assertEquals(0,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,source));
        assertEquals(0,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
        assertEquals("READY",jdbcTemplate.queryForObject("SELECT state FROM record_work_items WHERE id=?",String.class,work));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT accepted_submission_id FROM protected_submission_attempts WHERE attempt_id=?",UUID.class,attempt));
        assertEquals(sourceXml,jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?",String.class,source));

        assertNull(pin.reconcile(statusOf.apply(sendM3("GET",statusUrl,null,null).body())));
        // Real binary HTTP ingress, independently qualified with the synthetic
        // signed image scope. The rollback above still exercises the same
        // actual attachment transaction; no production V2 authority is added.
        String boundary="u06ImageBoundary"+UUID.randomUUID().toString().replace("-","");
        byte[] exact=syntheticImageMultipart(boundary,fixture.xml(),fixture.filename(),"image/png",fixture.image(),false);
        byte[] altered=fixture.image(); altered[altered.length-1]^=1;
        byte[] wrongBytes=syntheticImageMultipart(boundary,fixture.xml(),fixture.filename(),"image/png",altered,false);
        byte[] wrongXml=syntheticImageMultipart(boundary,fixture.xml().replace(
                org.odk.platform.service.ExplicitNewImageTransactionFixture.VALUE,"Changed scalar"),
                fixture.filename(),"image/png",fixture.image(),false);
        byte[] wrongMime=syntheticImageMultipart(boundary,fixture.xml(),fixture.filename(),"image/jpeg",fixture.image(),false);
        byte[] duplicate=syntheticImageMultipart(boundary,fixture.xml(),fixture.filename(),"image/png",fixture.image(),true);
        String syntheticUrl=projectBase+"/u06-synthetic-image-acceptance/"+work;
        java.util.function.BiFunction<byte[],UUID,HttpRequest.Builder> syntheticUpload=(body,receipt)->HttpRequest.newBuilder(
                localUri(syntheticUrl)).timeout(Duration.ofSeconds(40))
                .header("Authorization",authorization)
                .header("X-DataCollector-Work-Item-Id",work.toString())
                .header("X-DataCollector-Attempt-Id",attempt.toString())
                .header("X-U06-Synthetic-Receipt-Id",receipt.toString())
                .header("Content-Type","multipart/form-data; boundary="+boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        java.util.function.Function<byte[],HttpRequest> genericUpload=body->HttpRequest.newBuilder(
                localUri(projectBase+"/submission")).timeout(Duration.ofSeconds(20))
                .header("Authorization",authorization)
                .header("X-DataCollector-Work-Item-Id",work.toString())
                .header("X-DataCollector-Attempt-Id",attempt.toString())
                .header("Content-Type","multipart/form-data; boundary="+boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var bodyHandler=HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8);
        var barrier=new SyntheticCompletionController.ImageFixture(TEST_PROJECT_ID,work,attempt,fixture,
                new java.util.concurrent.CountDownLatch(1),new java.util.concurrent.CountDownLatch(1));
        syntheticCompletionHttp.registerImage(barrier);
        try {
            for(byte[] rejected:java.util.List.of(wrongBytes,wrongXml,wrongMime,duplicate)) {
                assertEquals(409,client.send(syntheticUpload.apply(rejected,fixture.receiptId()).build(),bodyHandler).statusCode());
            }
            assertEquals(409,client.send(syntheticUpload.apply(exact,UUID.randomUUID()).build(),bodyHandler).statusCode());
            assertEquals(409,client.send(syntheticUpload.apply(exact,fixture.receiptId())
                    .setHeader("X-DataCollector-Attempt-Id",UUID.randomUUID().toString()).build(),bodyHandler).statusCode());
            assertEquals(409,client.send(syntheticUpload.apply(exact,fixture.receiptId())
                    .setHeader("X-DataCollector-Work-Item-Id",UUID.randomUUID().toString()).build(),bodyHandler).statusCode());
            // The signed body alone is not sufficient: current synthetic veto
            // denies even the exact body, and real protected account scope
            // is enforced by the generic intake, not the synthetic fixture.
            syntheticCompletionHttp.setImageVeto(work,true);
            assertEquals(409,client.send(syntheticUpload.apply(exact,fixture.receiptId()).build(),bodyHandler).statusCode());
            syntheticCompletionHttp.setImageVeto(work,false);
            String otherUsername="u06-media-other-"+UUID.randomUUID();
            String otherPassword="synthetic-other-image-pass";
            UUID otherActor=ensureAppUser(otherUsername,otherPassword);
            ensureAppUserAssignment(otherActor,owner,form);
            String otherAuth="Basic "+Base64.getEncoder().encodeToString(
                    (otherUsername+":"+otherPassword).getBytes(StandardCharsets.UTF_8));
            assertEquals(404,client.send(syntheticUpload.apply(exact,fixture.receiptId())
                    .setHeader("Authorization",otherAuth).build(),bodyHandler).statusCode());
            assertEquals(409,client.send(genericUpload.apply(wrongBytes),bodyHandler).statusCode());
            assertEquals("BOUND_EXACT_CONTENT_ADMISSIBLE",
                    mapper.readTree(sendM3("GET",statusUrl,null,null).body()).get("state").asText());
            assertEquals(0,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,instance));
            assertEquals(0,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,source));
            assertEquals(0,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
            assertNull(pin.reconcile(statusOf.apply(sendM3("GET",statusUrl,null,null).body())));

            // Actual connection: send once, wait until the genuine intake
            // transaction has committed, then cancel before acknowledgement.
            // No artificial success, short timing guess, or retransmission.
            var lost=client.sendAsync(syntheticUpload.apply(exact,fixture.receiptId())
                    .header("X-U06-Synthetic-Delay-Image-Response","once").build(),bodyHandler);
            try {
                assertTrue(barrier.committed().await(25,java.util.concurrent.TimeUnit.SECONDS),
                        "Synthetic binary HTTP ingress did not commit");
                assertFalse(lost.isDone(),"Acknowledgement must remain withheld");
                assertTrue(lost.cancel(true),"Client must cancel the unacknowledged request");
                assertTrue(lost.isCancelled());
            } finally {barrier.releaseResponse().countDown();}
        } finally {syntheticCompletionHttp.removeImage(work);}

        // Recover using only the authenticated generic completed status. Verify
        // the exact stored XML and image, not a success body from the POST.
        UUID accepted=jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?",UUID.class,instance);
        var committed=new Stored(accepted,java.nio.file.Path.of(jdbcTemplate.queryForObject(
                "SELECT storage_path FROM submission_attachments WHERE submission_id=? AND file_name=?",
                String.class,accepted,fixture.filename())));
        assertEquals(fixture.xml(),jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?",String.class,accepted));
        assertArrayEquals(fixture.image(),java.nio.file.Files.readAllBytes(committed.file()));
        assertEquals(fixture.imageSha256(),jdbcTemplate.queryForObject(
                "SELECT content_hash FROM submission_attachments WHERE submission_id=?",String.class,accepted));
        assertEquals(1,jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM submission_attachments a JOIN submission_answers s ON s.id=a.answer_id
                WHERE a.submission_id=? AND s.submission_id=? AND s.value_text=?
                """,Integer.class,accepted,accepted,fixture.filename()));
        var recovered=sendM3("GET",statusUrl,null,null);
        assertEquals(200,recovered.statusCode());
        var status=mapper.readTree(recovered.body());
        assertEquals("COMPLETED_VERIFIED",status.get("state").asText());
        assertEquals(committed.child().toString(),status.get("completion").get("submissionId").asText());
        assertEquals(fixture.wireSha256(),status.get("attempt").get("wireSha256").asText());
        assertEquals(1,status.get("completion").get("attachments").size());
        assertEquals(fixture.imageSha256(),status.get("completion").get("attachments").get(0).get("sha256").asText());
        String candidate=pin.reconcile(statusOf.apply(recovered.body()));
        assertNotNull(candidate);
        assertTrue(candidate.matches("[0-9a-f]{64}"));
        // Deliberate exact replay via the real generic OpenRosa HTTP route
        // after recovery, plus changed-byte rejection. Neither may add rows.
        assertEquals(201,client.send(genericUpload.apply(exact),bodyHandler).statusCode());
        assertEquals(409,client.send(genericUpload.apply(wrongBytes),bodyHandler).statusCode());
        assertEquals(committed.child(),jdbcTemplate.queryForObject(
                "SELECT accepted_submission_id FROM protected_submission_attempts WHERE attempt_id=?",UUID.class,attempt));
        assertEquals(candidate,pin.reconcile(statusOf.apply(sendM3("GET",statusUrl,null,null).body())));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,instance));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,source));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submission_attachments WHERE submission_id=?",Integer.class,committed.child()));
        assertEquals(sourceXml,jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?",String.class,source));

        // Disposable file only: detect corruption, do not acknowledge or silently repair.
        byte[] corrupt=fixture.image(); corrupt[corrupt.length-1]^=1;
        java.nio.file.Files.write(committed.file(),corrupt);
        try {
            assertEquals(409,sendM3("GET",statusUrl,null,null).statusCode());
            assertEquals(409,client.send(genericUpload.apply(exact),bodyHandler).statusCode());
            assertArrayEquals(corrupt,java.nio.file.Files.readAllBytes(committed.file()));
        } finally {java.nio.file.Files.write(committed.file(),fixture.image());}
        var repaired=sendM3("GET",statusUrl,null,null);
        assertEquals(200,repaired.statusCode());
        assertEquals(candidate,pin.reconcile(statusOf.apply(repaired.body())));
    }

    @Test
    void u08ProtectedAmendmentSerializesSourceAndReplaysWithoutAnotherArchive() throws Exception {
        UUID target = m3VersionTwo();
        String sourceInstance = "uuid:" + UUID.randomUUID();
        String sourceXml = m3Xml("1", sourceInstance, null, "U08 amendment original");
        assertEquals(201, sendM3("POST", projectBase + "/submission", multipartM3(sourceXml), null).statusCode());
        UUID source = jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?",
                UUID.class, sourceInstance);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        record Candidate(UUID work, UUID attempt, String instance, String url, String body) {}
        java.util.List<Candidate> candidates = new java.util.ArrayList<>();
        for (int i = 0; i < 2; i++) {
            var created = sendM3("POST", projectBase + "/record-work-items",
                    m3CreateWork(source, target, "AMENDMENT", null, "u08-amend-" + UUID.randomUUID()), null);
            assertEquals(201, created.statusCode(), created.body());
            UUID work = UUID.fromString(mapper.readTree(created.body()).get("id").asText());
            String instance = "uuid:" + UUID.randomUUID();
            String reserveUrl = projectBase + "/record-work-items/" + work + "/protected-attempt";
            var reserved = sendM3("POST", reserveUrl, mapper.writeValueAsString(java.util.Map.of(
                    "clientRequestId", UUID.randomUUID(), "instanceId", instance)), null);
            assertEquals(200, reserved.statusCode(), reserved.body());
            var view = mapper.readTree(reserved.body());
            UUID attempt = UUID.fromString(view.get("attemptId").asText());
            UUID actor = UUID.fromString(view.get("actorId").asText());
            String url = reserveUrl + "/" + attempt;
            String xml = m3Xml("2", instance, sourceInstance, "U08 amendment exact " + i);
            var parts = new org.springframework.util.LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
            parts.add("xml_submission_file", new org.springframework.mock.web.MockMultipartFile(
                    "xml_submission_file", "submission.xml", "text/xml", xml.getBytes(StandardCharsets.UTF_8)));
            String digest = org.odk.platform.service.ProtectedSubmissionCommitment.fromMultipart(
                    new org.odk.platform.service.ProtectedSubmissionCommitment.Binding(TEST_PROJECT_ID, actor,
                            work, source, target, attempt, instance,
                            org.odk.platform.service.RecordWorkService.WorkType.AMENDMENT), parts);
            assertEquals(200, sendM3("POST", url + "/commitment",
                    mapper.writeValueAsString(java.util.Map.of("wireSha256", digest)), null).statusCode());
            assertEquals("BOUND_EXACT_CONTENT_ADMISSIBLE",
                    mapper.readTree(sendM3("GET", url, null, null).body()).get("state").asText());
            candidates.add(new Candidate(work, attempt, instance, url,
                    multipartM3(xml).replace("filename=\"record.xml\"", "filename=\"submission.xml\"")));
        }
        java.util.function.BiFunction<Candidate, String, HttpRequest> upload = (c, body) ->
                HttpRequest.newBuilder(localUri(projectBase + "/submission")).timeout(Duration.ofSeconds(20))
                    .header("Authorization", authorization)
                    .header("X-DataCollector-Work-Item-Id", c.work().toString())
                    .header("X-DataCollector-Attempt-Id", c.attempt().toString())
                    .header("Content-Type", "multipart/form-data; boundary=m3Boundary")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        Candidate a = candidates.get(0), b = candidates.get(1);
        assertEquals(409, sendM3("POST", projectBase + "/submission", a.body(), a.work().toString()).statusCode());
        assertEquals(409, client.send(upload.apply(a, a.body().replace(
                "<deprecatedID>" + sourceInstance + "</deprecatedID>", "")),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",
                Integer.class, source));
        var first = client.sendAsync(upload.apply(a, a.body()), HttpResponse.BodyHandlers.ofString());
        var second = client.sendAsync(upload.apply(b, b.body()), HttpResponse.BodyHandlers.ofString());
        int firstStatus = first.get().statusCode(), secondStatus = second.get().statusCode();
        assertEquals(List.of(201, 409), java.util.stream.Stream.of(firstStatus, secondStatus).sorted().toList());
        Candidate winner = firstStatus == 201 ? a : b;
        Candidate loser = firstStatus == 201 ? b : a;
        assertEquals(409, sendM3("GET", loser.url(), null, null).statusCode());
        assertEquals(409, client.send(upload.apply(loser, loser.body()), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(201, client.send(upload.apply(winner, winner.body()), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, client.send(upload.apply(winner, winner.body().replace("U08 amendment exact", "U08 changed")),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        UUID child = jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?", UUID.class, winner.instance());
        assertEquals(child, jdbcTemplate.queryForObject("SELECT accepted_submission_id FROM protected_submission_attempts WHERE work_item_id=?",
                UUID.class, winner.work()));
        assertNull(jdbcTemplate.queryForObject("SELECT accepted_submission_id FROM protected_submission_attempts WHERE work_item_id=?",
                UUID.class, loser.work()));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?", Integer.class, loser.instance()));
        assertEquals(sourceXml, jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?", String.class, source));
        assertEquals(sourceXml, jdbcTemplate.queryForObject("SELECT xml_content FROM submission_versions WHERE submission_id=?", String.class, source));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submission_versions WHERE submission_id=?", Integer.class, source));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM record_links WHERE source_submission_id=? AND child_submission_id=?
                  AND work_item_id=? AND link_type='AMENDMENT' AND visit_key IS NULL
                """, Integer.class, source, child, winner.work()));
        var completed = sendM3("GET", winner.url(), null, null);
        assertEquals(200, completed.statusCode(), completed.body());
        assertEquals("COMPLETED_VERIFIED", mapper.readTree(completed.body()).get("state").asText());
        jdbcTemplate.update("UPDATE submission_versions SET xml_content=? WHERE submission_id=?", sourceXml + " ", source);
        try {
            assertEquals(409, sendM3("GET", winner.url(), null, null).statusCode());
            assertEquals(409, client.send(upload.apply(winner, winner.body()), HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            jdbcTemplate.update("UPDATE submission_versions SET xml_content=? WHERE submission_id=?", sourceXml, source);
        }
        assertEquals(200, sendM3("GET", winner.url(), null, null).statusCode());
    }

    @Test
    void u08ProtectedFollowUpRequiresImmutableBoundAttemptAndCommitsExactlyOnce() throws Exception {
        UUID target = m3VersionTwo();
        String sourceInstance = "uuid:" + UUID.randomUUID();
        assertEquals(201, sendM3("POST", projectBase + "/submission",
                multipartM3(m3Xml("1", sourceInstance, null, "U08 source")), null).statusCode());
        UUID source = jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?",
                UUID.class, sourceInstance);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var created = sendM3("POST", projectBase + "/record-work-items",
                m3CreateWork(source, target, "FOLLOW_UP", "u08-" + UUID.randomUUID(),
                        "u08-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode());
        UUID work = UUID.fromString(mapper.readTree(created.body()).get("id").asText());
        String instance = "uuid:" + UUID.randomUUID();
        String reserveUrl = projectBase + "/record-work-items/" + work + "/protected-attempt";
        String reserve = mapper.writeValueAsString(java.util.Map.of("clientRequestId", UUID.randomUUID(),
                "instanceId", instance));
        var reserved = sendM3("POST", reserveUrl, reserve, null);
        assertEquals(200, reserved.statusCode(), reserved.body());
        var view = mapper.readTree(reserved.body());
        assertEquals(11, view.size());
        assertTrue(view.has("wireSha256") && view.get("wireSha256").isNull());
        assertTrue(view.has("acceptedSubmissionId") && view.get("acceptedSubmissionId").isNull());
        assertEquals(view, mapper.readTree(sendM3("POST", reserveUrl, reserve, null).body()));
        UUID attempt = UUID.fromString(view.get("attemptId").asText());
        UUID actor = UUID.fromString(view.get("actorId").asText());
        String statusUrl = reserveUrl + "/" + attempt;
        var unbound = sendM3("GET", statusUrl, null, null);
        assertEquals(200, unbound.statusCode());
        assertTrue(unbound.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        var unboundStatus = mapper.readTree(unbound.body());
        assertEquals("RESERVED_UNBOUND", unboundStatus.get("state").asText());
        assertEquals(3, unboundStatus.size());
        assertTrue(unboundStatus.has("completion") && unboundStatus.get("completion").isNull());
        assertEquals(401, client.send(HttpRequest.newBuilder(localUri(statusUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        String xml = m3Xml("2", instance, null, "U08 exact content");
        var parts = new org.springframework.util.LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
        parts.add("xml_submission_file", new org.springframework.mock.web.MockMultipartFile(
                "xml_submission_file", "submission.xml", "text/xml", xml.getBytes(StandardCharsets.UTF_8)));
        String digest = org.odk.platform.service.ProtectedSubmissionCommitment.fromMultipart(
                new org.odk.platform.service.ProtectedSubmissionCommitment.Binding(TEST_PROJECT_ID, actor,
                        work, source, target, attempt, instance,
                        org.odk.platform.service.RecordWorkService.WorkType.FOLLOW_UP), parts);
        String bindUrl = reserveUrl + "/" + attempt + "/commitment";
        String bind = mapper.writeValueAsString(java.util.Map.of("wireSha256", digest));
        assertEquals(200, sendM3("POST", bindUrl, bind, null).statusCode());
        assertEquals(200, sendM3("POST", bindUrl, bind, null).statusCode());
        var bound = mapper.readTree(sendM3("GET", statusUrl, null, null).body());
        assertEquals("BOUND_EXACT_CONTENT_ADMISSIBLE", bound.get("state").asText());
        assertEquals(digest, bound.get("attempt").get("wireSha256").asText());
        assertTrue(bound.get("completion").isNull());
        UUID form = UUID.fromString(view.get("formId").asText());
        // A second collector with access to the same form is still not the owner.
        String otherUser = "u08_other_" + UUID.randomUUID().toString().replace("-", "");
        String otherPassword = "synthetic-u08-other-only";
        UUID otherActor = ensureAppUser(otherUser, otherPassword);
        ensureAppUserAssignment(otherActor, ensureFixtureOwner(), form);
        String otherAuth = "Basic " + java.util.Base64.getEncoder().encodeToString(
                (otherUser + ":" + otherPassword).getBytes(StandardCharsets.UTF_8));
        assertEquals(404, client.send(HttpRequest.newBuilder(localUri(statusUrl))
                .header("Authorization", otherAuth).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, client.send(HttpRequest.newBuilder(localUri(bindUrl))
                .header("Authorization", otherAuth).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(bind)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, sendM3("GET", reserveUrl + "/" + UUID.randomUUID(), null, null).statusCode());
        assertEquals(409, sendM3("POST", bindUrl,
                mapper.writeValueAsString(java.util.Map.of("wireSha256", "0".repeat(64))), null).statusCode());
        String body = multipartM3(xml).replace("filename=\"record.xml\"", "filename=\"submission.xml\"");
        assertEquals(409, sendM3("POST", projectBase + "/submission", body, null).statusCode());
        assertEquals(409, sendM3("POST", projectBase + "/submission", body, work.toString()).statusCode());
        java.util.function.Function<String, HttpRequest> upload = content -> HttpRequest.newBuilder(
                localUri(projectBase + "/submission")).timeout(Duration.ofSeconds(20))
                .header("Authorization", authorization)
                .header("X-DataCollector-Work-Item-Id", work.toString())
                .header("X-DataCollector-Attempt-Id", attempt.toString())
                .header("Content-Type", "multipart/form-data; boundary=m3Boundary")
                .POST(HttpRequest.BodyPublishers.ofString(content, StandardCharsets.UTF_8)).build();
        assertEquals(409, client.send(upload.apply(body.replace("U08 exact content", "U08 changed content")),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?",
                Integer.class, instance));
        // A known attempt ID never grants cross-account or revoked-assignment authority.
        var otherUpload = HttpRequest.newBuilder(localUri(projectBase + "/submission"))
                .header("Authorization", otherAuth)
                .header("X-DataCollector-Work-Item-Id", work.toString())
                .header("X-DataCollector-Attempt-Id", attempt.toString())
                .header("Content-Type", "multipart/form-data; boundary=m3Boundary")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        assertEquals(404, client.send(otherUpload, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(1, jdbcTemplate.update("""
                UPDATE app_user_projects SET status='INACTIVE'
                WHERE app_user_id=? AND project_id=? AND form_id=? AND status='ACTIVE'
                """, actor, TEST_PROJECT_ID, form));
        try {
            assertEquals(403, sendM3("GET", statusUrl, null, null).statusCode());
            assertEquals(403, sendM3("POST", bindUrl, bind, null).statusCode());
            assertEquals(403, client.send(upload.apply(body), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?",
                    Integer.class, instance));
            assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM record_links WHERE work_item_id=?",
                    Integer.class, work));
            assertNull(jdbcTemplate.queryForObject(
                    "SELECT accepted_submission_id FROM protected_submission_attempts WHERE work_item_id=?",
                    UUID.class, work));
        } finally {
            jdbcTemplate.update("""
                    UPDATE app_user_projects SET status='ACTIVE'
                    WHERE app_user_id=? AND project_id=? AND form_id=?
                    """, actor, TEST_PROJECT_ID, form);
        }
        // Competing exact requests may only produce one acceptance.
        var one = client.sendAsync(upload.apply(body), HttpResponse.BodyHandlers.ofString());
        var two = client.sendAsync(upload.apply(body), HttpResponse.BodyHandlers.ofString());
        var statuses = java.util.stream.Stream.of(one.get().statusCode(), two.get().statusCode()).sorted().toList();
        assertEquals(List.of(201, 201), statuses);
        UUID accepted = jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id=?",
                UUID.class, instance);
        assertEquals(accepted, jdbcTemplate.queryForObject(
                "SELECT accepted_submission_id FROM protected_submission_attempts WHERE work_item_id=?",
                UUID.class, work));
        assertEquals(accepted, jdbcTemplate.queryForObject(
                "SELECT completed_submission_id FROM record_work_items WHERE id=?", UUID.class, work));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM record_links WHERE work_item_id=?",
                Integer.class, work));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM submissions WHERE instance_id=?",
                Integer.class, instance));
        var completed = sendM3("GET", statusUrl, null, null);
        assertEquals(200, completed.statusCode(), completed.body());
        var complete = mapper.readTree(completed.body());
        assertEquals("COMPLETED_VERIFIED", complete.get("state").asText());
        assertEquals(accepted.toString(), complete.get("completion").get("submissionId").asText());
        assertEquals(digest, complete.get("attempt").get("wireSha256").asText());
        assertEquals(201, client.send(upload.apply(body), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, client.send(upload.apply(body.replace("U08 exact content", "U08 changed content")),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(409, sendM3("POST", projectBase + "/submission", body, null).statusCode());
        assertEquals(404, client.send(HttpRequest.newBuilder(localUri(statusUrl))
                .header("Authorization", otherAuth).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(404, client.send(otherUpload, HttpResponse.BodyHandlers.ofString()).statusCode());
        assertEquals(1, jdbcTemplate.update("""
                UPDATE app_user_projects SET status='INACTIVE'
                WHERE app_user_id=? AND project_id=? AND form_id=? AND status='ACTIVE'
                """, actor, TEST_PROJECT_ID, form));
        try {
            assertEquals(403, sendM3("GET", statusUrl, null, null).statusCode());
            assertEquals(403, client.send(upload.apply(body), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(accepted, jdbcTemplate.queryForObject(
                    "SELECT accepted_submission_id FROM protected_submission_attempts WHERE work_item_id=?",
                    UUID.class, work));
        } finally {
            jdbcTemplate.update("""
                    UPDATE app_user_projects SET status='ACTIVE'
                    WHERE app_user_id=? AND project_id=? AND form_id=?
                    """, actor, TEST_PROJECT_ID, form);
        }
        // A corrupted persisted XML must never be acknowledged as the original.
        jdbcTemplate.update("UPDATE submissions SET xml_content=? WHERE id=?", xml + " ", accepted);
        try {
            assertEquals(409, sendM3("GET", statusUrl, null, null).statusCode());
            assertEquals(409, client.send(upload.apply(body), HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            jdbcTemplate.update("UPDATE submissions SET xml_content=? WHERE id=?", xml, accepted);
        }
        assertEquals(200, sendM3("GET", statusUrl, null, null).statusCode());
        assertEquals(409, sendM3("POST", reserveUrl, reserve, null).statusCode());
    }

    @Test
    void m3NewSecondVisitIsNewSubmissionAndNeverReplacesVisitOne() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String firstInstance = "uuid:" + UUID.randomUUID();
        var first = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", firstInstance, null, "Household at Visit One")), null);
        assertEquals(201, first.statusCode(), first.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, firstInstance);
        String sourceXml = jdbcTemplate.queryForObject(
            "SELECT xml_content FROM submissions WHERE id = ?", String.class, sourceId);

        String requestId = "visit-" + UUID.randomUUID();
        String visitKey = "2026-Q4-second-visit-" + UUID.randomUUID();
        String payload = m3CreateWork(sourceId, targetVersion, "FOLLOW_UP", visitKey, requestId);
        var created = sendM3("POST", projectBase + "/record-work-items", payload, null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();

        var retriedTask = sendM3("POST", projectBase + "/record-work-items", payload, null);
        assertEquals(201, retriedTask.statusCode());
        assertEquals(workId, new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(retriedTask.body()).get("id").asText());

        var preparation = sendM3("GET",
            projectBase + "/record-work-items/" + workId + "/prepare", null, null);
        assertEquals(200, preparation.statusCode(), preparation.body());
        assertTrue(preparation.body().contains("WITHOUT deprecatedID"));
        assertTrue(preparation.body().contains("mappingApprovalRequired"));
        assertTrue(preparation.body().contains("version=\\\"2\\\""));
        var preparedJson = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(preparation.body());
        assertEquals(SAMPLE_XFORM_XML, preparedJson.get("sourceXFormXml").asText(),
            "Historic source version must be the exact version-one XForm");
        assertNotEquals(preparedJson.get("sourceXFormXml").asText(),
            preparedJson.get("targetXFormXml").asText(),
            "Never substitute the current/target schema for the original");


        String evidenceUrl = projectBase + "/record-work-items/" + workId + "/completion-evidence";
        assertEquals(409, sendM3("GET", evidenceUrl, null, null).statusCode());
        String secondInstance = "uuid:" + UUID.randomUUID();
        String mediaName = "synthetic-evidence.txt";
        String mediaBytes = "Synthetic attachment evidence only";
        String secondXml = m3Xml("2", secondInstance, null, mediaName);
        String body = multipartM3(secondXml).replace("--m3Boundary--\r\n",
            "--m3Boundary\r\nContent-Disposition: form-data; name=\"synthetic-evidence.txt\"; filename=\"synthetic-evidence.txt\"\r\n" +
            "Content-Type: text/plain\r\n\r\n" + mediaBytes + "\r\n--m3Boundary--\r\n");
        var second = sendM3("POST", projectBase + "/submission", body, workId);
        assertEquals(201, second.statusCode(), second.body());
        assertEquals(sourceXml, jdbcTemplate.queryForObject(
            "SELECT xml_content FROM submissions WHERE id = ?", String.class, sourceId));
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM record_links
            WHERE source_submission_id = ? AND link_type = 'FOLLOW_UP'
            """, Integer.class, sourceId));
        assertEquals(0, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM submission_versions WHERE submission_id = ?",
            Integer.class, sourceId));

        var timeline = sendM3("GET", projectBase + "/records/" + sourceId + "/timeline",
            null, null);
        assertEquals(200, timeline.statusCode(), timeline.body());
        assertTrue(timeline.body().contains(secondInstance));
        assertTrue(timeline.body().contains(visitKey));
        assertTrue(timeline.body().contains("FOLLOW_UP"));

        var proof = sendM3("GET", evidenceUrl, null, null);
        assertEquals(200, proof.statusCode(), proof.body());
        assertTrue(proof.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
        var evidence = new com.fasterxml.jackson.databind.ObjectMapper().readTree(proof.body());
        UUID childId = jdbcTemplate.queryForObject("SELECT id FROM submissions WHERE instance_id = ?",
            UUID.class, secondInstance);
        assertEquals(workId, evidence.get("workId").asText());
        assertEquals(sourceId.toString(), evidence.get("sourceSubmissionId").asText());
        assertEquals(firstInstance, evidence.get("sourceInstanceId").asText());
        assertEquals(targetVersion.toString(), evidence.get("targetFormVersionId").asText());
        assertEquals(childId.toString(), evidence.get("submissionId").asText());
        assertEquals(secondInstance, evidence.get("instanceId").asText());
        assertEquals(visitKey, evidence.get("visitKey").asText());
        assertEquals(secondXml.getBytes(StandardCharsets.UTF_8).length, evidence.get("xmlBytes").asInt());
        assertEquals(java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(secondXml.getBytes(StandardCharsets.UTF_8))), evidence.get("xmlSha256").asText());
        assertEquals(1, evidence.get("attachments").size());
        var attachment = evidence.get("attachments").get(0);
        assertEquals(mediaName, attachment.get("filename").asText());
        assertEquals("text/plain", attachment.get("mime").asText());
        assertEquals(mediaBytes.getBytes(StandardCharsets.UTF_8).length, attachment.get("bytes").asLong());
        assertEquals(java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(mediaBytes.getBytes(StandardCharsets.UTF_8))), attachment.get("sha256").asText());
        assertFalse(proof.body().contains(mediaBytes));
        assertFalse(proof.body().contains("<data"));
        assertFalse(proof.body().contains("storagePath"));
        assertEquals(404, sendM3("GET", projectBase + "/record-work-items/" +
            UUID.randomUUID() + "/completion-evidence", null, null).statusCode());
        var other = ensureAppUser("u06_evidence_other", "synthetic-evidence-only");
        ensureAppUserAssignment(other, ensureFixtureOwner(), UUID.fromString(evidence.get("formId").asText()));
        String otherAuth = "Basic " + Base64.getEncoder().encodeToString(
            "u06_evidence_other:synthetic-evidence-only".getBytes(StandardCharsets.UTF_8));
        var denied = client.send(HttpRequest.newBuilder(localUri(evidenceUrl))
            .header("Authorization", otherAuth).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(404, denied.statusCode());
        assertFalse(denied.body().contains(childId.toString()));
        // Preserve the independent #33 negative authentication and revocation coverage
        // against the canonical #34 response contract.
        assertEquals(401, client.send(HttpRequest.newBuilder(localUri(evidenceUrl)).GET().build(),
            HttpResponse.BodyHandlers.ofString()).statusCode());
        UUID evidenceOwner = jdbcTemplate.queryForObject(
            "SELECT submitted_by_id FROM submissions WHERE id = ?", UUID.class, childId);
        UUID evidenceForm = UUID.fromString(evidence.get("formId").asText());
        int assignmentChanges = jdbcTemplate.update(
            "UPDATE app_user_projects SET status = 'INACTIVE' WHERE app_user_id = ? AND project_id = ? AND form_id = ? AND status = 'ACTIVE'",
            evidenceOwner, TEST_PROJECT_ID, evidenceForm);
        assertEquals(1, assignmentChanges);
        try {
            assertEquals(403, sendM3("GET", evidenceUrl, null, null).statusCode());
        } finally {
            jdbcTemplate.update(
                "UPDATE app_user_projects SET status = 'ACTIVE' WHERE app_user_id = ? AND project_id = ? AND form_id = ?",
                evidenceOwner, TEST_PROJECT_ID, evidenceForm);
        }
        assertFalse(proof.body().contains(jdbcTemplate.queryForObject(
            "SELECT storage_path FROM submission_attachments WHERE submission_id = ?", String.class, childId)));
        var storedPath = java.nio.file.Path.of(jdbcTemplate.queryForObject(
            "SELECT storage_path FROM submission_attachments WHERE submission_id = ?", String.class, childId));
        byte[] originalBytes = java.nio.file.Files.readAllBytes(storedPath);
        byte[] corrupt = originalBytes.clone();
        corrupt[0] ^= 1;
        try {
            java.nio.file.Files.write(storedPath, corrupt);
            assertEquals(409, sendM3("GET", evidenceUrl, null, null).statusCode());
            assertArrayEquals(corrupt, java.nio.file.Files.readAllBytes(storedPath));
        } finally { java.nio.file.Files.write(storedPath, originalBytes); }
        assertEquals(evidence, new com.fasterxml.jackson.databind.ObjectMapper().readTree(
            sendM3("GET", evidenceUrl, null, null).body()));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM record_links WHERE work_item_id = ?",
            Integer.class, UUID.fromString(workId)));

        // A malicious second completion with a different instance ID must roll
        // the new submission back, not create another linked visit.
        String invalidInstance = "uuid:" + UUID.randomUUID();
        var retry = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("2", invalidInstance, null, "Duplicate second visit")), workId);
        assertEquals(409, retry.statusCode(), retry.body());
        assertEquals(0, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM submissions WHERE instance_id = ?",
            Integer.class, invalidInstance));
    }

    @Test
    void m3AmendmentOnPublishedVersionTwoPreservesVersionOneHistory() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String firstInstance = "uuid:" + UUID.randomUUID();
        var initial = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", firstInstance, null, "Prior answers")), null);
        assertEquals(201, initial.statusCode(), initial.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, firstInstance);
        UUID sourceVersion = jdbcTemplate.queryForObject(
            "SELECT form_version_id FROM submissions WHERE id = ?", UUID.class, sourceId);
        String payload = m3CreateWork(sourceId, targetVersion, "AMENDMENT", null,
            "amend-" + UUID.randomUUID());
        var created = sendM3("POST", projectBase + "/record-work-items", payload, null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();

        String amendedInstance = "uuid:" + UUID.randomUUID();
        var replacement = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("2", amendedInstance, firstInstance, "Corrected answers")), workId);
        assertEquals(201, replacement.statusCode(), replacement.body());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM record_links
            WHERE source_submission_id = ? AND link_type = 'AMENDMENT'
            """, Integer.class, sourceId));
        assertEquals(sourceVersion, jdbcTemplate.queryForObject("""
            SELECT source_form_version_id FROM submission_versions
            WHERE submission_id = ? ORDER BY created_at DESC LIMIT 1
            """, UUID.class, sourceId));
        assertEquals(targetVersion, jdbcTemplate.queryForObject(
            "SELECT form_version_id FROM submissions WHERE instance_id = ?",
            UUID.class, amendedInstance));
    }

    private UUID m3SeparateFollowUpForm() {
        String followUpId = "m3_followup_form";
        List<UUID> formIds = jdbcTemplate.query(
            "SELECT id FROM xforms WHERE project_id = ? AND xmlns = ?",
            (rs, row) -> rs.getObject("id", UUID.class), TEST_PROJECT_ID, followUpId);
        UUID owner = ensureFixtureOwner();
        UUID formId;
        if (formIds.isEmpty()) {
            formId = UUID.randomUUID();
            String xform = SAMPLE_XFORM_XML.replace(TEST_FORM_XMLNS, followUpId)
                .replace("M2 Synthetic HTTP Form", "Second Household Visit");
            jdbcTemplate.update("""
                    INSERT INTO xforms
                    (id, title, description, xmlns, version, xml_content, is_published,
                     is_active, is_encrypted, settings, metadata, published_at,
                     project_id, created_by_id, updated_by_id, published_by_id,
                     created_at, updated_at)
                    VALUES (?, 'Second Household Visit', 'Independent periodic observation',
                     ?, '1', ?, true, true, false, '{}', '{}', CURRENT_TIMESTAMP,
                     ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, formId, followUpId, xform, TEST_PROJECT_ID, owner, owner, owner);
            UUID versionId = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO form_versions
                    (id, form_id, version, xml_content, xmlns, status,
                     is_published, is_latest, settings, metadata,
                     published_at, published_by, created_by, created_by_id, published_by_id,
                     created_at, updated_at)
                    VALUES (?, ?, '1', ?, ?, 'PUBLISHED', true, true, '{}', '{}',
                     CURRENT_TIMESTAMP, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, versionId, formId, xform, followUpId, owner, owner, owner, owner);
        } else {
            formId = formIds.get(0);
        }
        UUID appUser = jdbcTemplate.queryForObject(
            "SELECT id FROM app_users WHERE username = 'm2_synthetic_appuser'", UUID.class);
        Integer assignments = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM app_user_projects
            WHERE app_user_id = ? AND project_id = ? AND form_id = ? AND status = 'ACTIVE'
            """, Integer.class, appUser, TEST_PROJECT_ID, formId);
        if (assignments == null || assignments == 0) {
            jdbcTemplate.update("""
                    INSERT INTO app_user_projects
                    (id, app_user_id, project_id, form_id, assigned_by,
                     status, metadata, assigned_at, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 'ACTIVE', '{}',
                     CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), appUser, TEST_PROJECT_ID, formId, owner);
        }
        return jdbcTemplate.queryForObject("""
            SELECT id FROM form_versions WHERE form_id = ? AND version = '1'
            """, UUID.class, formId);
    }

    @Test
    void m3FollowUpMayUseDifferentAssignedQuestionnaireButAmendmentMayNot() throws Exception {
        UUID targetVersion = m3SeparateFollowUpForm();
        String originalInstance = "uuid:" + UUID.randomUUID();
        var original = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", originalInstance, null, "Initial census form")), null);
        assertEquals(201, original.statusCode(), original.body());
        UUID originalId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, originalInstance);

        var illegalAmendment = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(originalId, targetVersion, "AMENDMENT", null,
                "invalid-cross-form-" + UUID.randomUUID()), null);
        assertEquals(400, illegalAmendment.statusCode());

        String visitKey = "revisit-different-form-" + UUID.randomUUID();
        var visit = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(originalId, targetVersion, "FOLLOW_UP", visitKey,
                "visit-" + UUID.randomUUID()), null);
        assertEquals(201, visit.statusCode(), visit.body());
        String taskId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(visit.body()).get("id").asText();

        String newInstance = "uuid:" + UUID.randomUUID();
        String xml = m3Xml("1", newInstance, null, "Periodic household observation")
            .replace(TEST_FORM_XMLNS, "m3_followup_form");
        var recordedVisit = sendM3("POST", projectBase + "/submission", multipartM3(xml), taskId);
        assertEquals(201, recordedVisit.statusCode(), recordedVisit.body());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM record_links
            WHERE source_submission_id = ? AND link_type = 'FOLLOW_UP'
            """, Integer.class, originalId));
        assertNotEquals(
            jdbcTemplate.queryForObject("SELECT form_id FROM submissions WHERE id = ?",
                UUID.class, originalId),
            jdbcTemplate.queryForObject("SELECT form_id FROM submissions WHERE instance_id = ?",
                UUID.class, newInstance));
    }

    @Test
    void m3bCatalogLimitsAmendmentsToSourceFormAndVisitsToAssignedForms() throws Exception {
        UUID newerVersion = m3VersionTwo();
        UUID followUpVersion = m3SeparateFollowUpForm();
        String instance = "uuid:" + UUID.randomUUID();
        var initial = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", instance, null, "Version catalog owner")), null);
        assertEquals(201, initial.statusCode(), initial.body());
        UUID original = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, instance);

        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var amendment = sendM3("GET", projectBase + "/records/" + original
            + "/target-versions?workType=AMENDMENT", null, null);
        assertEquals(200, amendment.statusCode(), amendment.body());
        var amendmentArray = mapper.readTree(amendment.body());
        assertTrue(amendmentArray.isArray());
        assertTrue(amendmentArray.size() >= 2, amendment.body());
        boolean foundV2 = false;
        for (var item : amendmentArray) {
            assertTrue(item.get("sameFormAsSource").asBoolean());
            assertNotEquals(followUpVersion.toString(),
                item.get("targetFormVersionId").asText());
            assertNotNull(item.get("formTitle"));
            assertFalse(item.has("xmlContent"),
                "The catalog must never expose full XForm or submitted answers");
            if (newerVersion.toString().equals(item.get("targetFormVersionId").asText())) {
                foundV2 = true;
            }
        }
        assertTrue(foundV2, "Published newer version must be selectable for amendment");

        var followUp = sendM3("GET", projectBase + "/records/" + original
            + "/target-versions?workType=FOLLOW_UP", null, null);
        assertEquals(200, followUp.statusCode(), followUp.body());
        boolean foundOtherForm = false;
        for (var item : mapper.readTree(followUp.body())) {
            if (followUpVersion.toString().equals(item.get("targetFormVersionId").asText())) {
                foundOtherForm = true;
                assertFalse(item.get("sameFormAsSource").asBoolean());
            }
        }
        assertTrue(foundOtherForm, "Assigned alternate questionnaire is a valid follow-up");

        var noType = sendM3("GET", projectBase + "/records/" + original
            + "/target-versions", null, null);
        assertEquals(400, noType.statusCode(), noType.body());

        UUID otherUser = ensureAppUser("m3b_catalog_other", "synthetic-catalog-only");
        UUID form = jdbcTemplate.queryForObject(
            "SELECT form_id FROM submissions WHERE id = ?", UUID.class, original);
        ensureAppUserAssignment(otherUser, ensureFixtureOwner(), form);
        String otherAuth = "Basic " + Base64.getEncoder().encodeToString(
            "m3b_catalog_other:synthetic-catalog-only".getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(localUri(projectBase + "/records/"
                + original + "/target-versions?workType=AMENDMENT"))
            .header("Authorization", otherAuth).GET().build();
        var denied = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(404, denied.statusCode(),
            "An enumerator may not enumerate another user's eligible versions");

        // Revoking a target form assignment must remove its entries from this list.
        UUID appUser = jdbcTemplate.queryForObject(
            "SELECT id FROM app_users WHERE username = 'm2_synthetic_appuser'", UUID.class);
        UUID alternateForm = jdbcTemplate.queryForObject(
            "SELECT form_id FROM form_versions WHERE id = ?", UUID.class, followUpVersion);
        jdbcTemplate.update("""
            UPDATE app_user_projects SET status = 'INACTIVE'
            WHERE app_user_id = ? AND project_id = ? AND form_id = ?
            """, appUser, TEST_PROJECT_ID, alternateForm);
        try {
            var revoked = sendM3("GET", projectBase + "/records/" + original
                + "/target-versions?workType=FOLLOW_UP", null, null);
            assertEquals(200, revoked.statusCode(), revoked.body());
            assertFalse(revoked.body().contains(followUpVersion.toString()),
                "Unassigned target must disappear from candidate catalog");
        } finally {
            jdbcTemplate.update("""
                UPDATE app_user_projects SET status = 'ACTIVE'
                WHERE app_user_id = ? AND project_id = ? AND form_id = ?
                """, appUser, TEST_PROJECT_ID, alternateForm);
        }
    }

    @Test
    void m3cMissingLegacySourceSchemaIsExplicitNullWithoutLatestFallback() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String instanceId = "uuid:" + UUID.randomUUID();
        var submission = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", instanceId, null, "Synthetic legacy orphan")), null);
        assertEquals(201, submission.statusCode(), submission.body());
        UUID original = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, instanceId);

        // Simulate an imported legacy Kobo record whose historic form-version
        // association was unavailable. The source remains owned and readable.
        jdbcTemplate.update(
            "UPDATE submissions SET form_version_id = NULL WHERE id = ?", original);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(original, targetVersion, "AMENDMENT", null,
                "m3c-legacy-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();

        var prep = sendM3("GET", projectBase + "/record-work-items/" + workId
            + "/prepare", null, null);
        assertEquals(200, prep.statusCode(), prep.body());
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(prep.body());
        assertTrue(json.get("sourceXFormXml").isNull(),
            "Unknown historic schema must be null, never replaced with target XForm");
        assertTrue(json.get("targetXFormXml").asText().contains("version=\"2\""));
        assertTrue(json.get("mappingApprovalRequired").asBoolean());
        assertEquals(instanceId, json.get("work").get("sourceInstanceId").asText());
    }

    @Test
    void m3UnknownFormVersionNeverFallsBackToLatest() throws Exception {
        String instance = "uuid:" + UUID.randomUUID();
        var response = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("9999", instance, null, "Never coerce form version")), null);
        assertEquals(400, response.statusCode(), response.body());
        assertEquals(0, jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM submissions WHERE instance_id = ?",
            Integer.class, instance));
    }

    @Test
    void m3OtherEnumeratorCannotDownloadOrAmendARecordTheyDoNotOwn() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String firstInstance = "uuid:" + UUID.randomUUID();
        var initial = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", firstInstance, null, "Private household answers")), null);
        assertEquals(201, initial.statusCode());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, firstInstance);
        UUID owner = ensureFixtureOwner();
        UUID otherUser = ensureAppUser("m3_other_enumerator", "synthetic-test-only-credential");
        UUID formId = jdbcTemplate.queryForObject(
            "SELECT id FROM xforms WHERE project_id = ? AND xmlns = ?",
            UUID.class, TEST_PROJECT_ID, TEST_FORM_XMLNS);
        ensureAppUserAssignment(otherUser, owner, formId);

        String otherAuth = "Basic " + Base64.getEncoder().encodeToString(
            "m3_other_enumerator:synthetic-test-only-credential".getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder prepare = HttpRequest.newBuilder(
            localUri(projectBase + "/records")).header("Authorization", otherAuth).GET();
        var records = client.send(prepare.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, records.statusCode());
        assertFalse(records.body().contains(firstInstance),
            "An assigned enumerator cannot enumerate a different enumerator's household records");

        String payload = m3CreateWork(sourceId, targetVersion, "AMENDMENT", null,
            "unauthorized-" + UUID.randomUUID());
        HttpRequest forbiddenCreate = HttpRequest.newBuilder(
                localUri(projectBase + "/record-work-items"))
            .header("Authorization", otherAuth)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build();
        var denial = client.send(forbiddenCreate, HttpResponse.BodyHandlers.ofString());
        assertEquals(404, denial.statusCode(),
            "Records outside the operator's permitted ownership should not be disclosed");
    }
    @Test
    void m3d4aOwnedReadyAmendmentReturnsExactHashesButNeverGrantsTransfer() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String originalInstance = "uuid:" + UUID.randomUUID();
        var initial = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", originalInstance, null,
                "M3D4A PRIVATE SYNTHETIC HOUSEHOLD ANSWER")), null);
        assertEquals(201, initial.statusCode(), initial.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, originalInstance);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "AMENDMENT", null,
                "m3d4a-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();

        String url = projectBase + "/record-work-items/" + workId + "/typed-mapping-authority";
        var response = sendM3("GET", url, null, null);
        assertEquals(200, response.statusCode(), response.body());
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body());
        assertEquals(workId, json.get("workId").asText());
        assertEquals(sourceId.toString(), json.get("sourceSubmissionId").asText());
        assertEquals(targetVersion.toString(), json.get("targetFormVersionId").asText());
        assertEquals("DENIED_TRUSTED_RULE_ISSUER_NOT_CONFIGURED", json.get("state").asText());
        assertEquals(0, json.get("approvedPaths").size());
        assertFalse(json.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(json.get("canTransfer").asBoolean());
        assertFalse(json.get("canSubmit").asBoolean());
        assertTrue(json.get("sourceXmlSha256").asText().matches("[0-9a-f]{64}"));
        assertTrue(json.get("sourceXFormSha256").asText().matches("[0-9a-f]{64}"));
        assertTrue(json.get("targetXFormSha256").asText().matches("[0-9a-f]{64}"));
        assertFalse(response.body().contains("PRIVATE SYNTHETIC HOUSEHOLD ANSWER"),
            "Authority discovery must not expose raw source answers");
        assertFalse(response.body().contains("<data"),
            "Authority discovery must not expose raw XML or XForms");

        var noAuth = send("GET", localUri(url), false, null, null);
        assertEquals(401, noAuth.statusCode());

        // No enumerator-controlled grant issuance API exists in 3B-4A.
        var unauthorizedIssue = sendM3("POST", url, "{\"approvedPaths\":[\"/data/name\"]}", null);
        assertTrue(unauthorizedIssue.statusCode() == 405 ||
            unauthorizedIssue.statusCode() == 404,
            "A normal app account must not be able to mint mapping grants");
    }

    @Test
    void m3d4aFollowUpAndMissingHistoricalSchemaAreNeverAuthorized() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String sourceInstance = "uuid:" + UUID.randomUUID();
        var initial = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", sourceInstance, null, "Independent source")), null);
        assertEquals(201, initial.statusCode(), initial.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, sourceInstance);

        var followUp = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "FOLLOW_UP",
                "visit-" + UUID.randomUUID(), "m3d4a-visit-" + UUID.randomUUID()), null);
        assertEquals(201, followUp.statusCode(), followUp.body());
        String followId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(followUp.body()).get("id").asText();
        var deniedVisit = sendM3("GET", projectBase + "/record-work-items/" +
            followId + "/typed-mapping-authority", null, null);
        assertEquals(200, deniedVisit.statusCode(), deniedVisit.body());
        var visitJson = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(deniedVisit.body());
        assertEquals("DENIED_INDEPENDENT_VISIT", visitJson.get("state").asText());
        assertEquals(0, visitJson.get("approvedPaths").size());

        // Simulate a separate imported legacy record without a known original
        // form version. This test never changes production data.
        String unknownVersionInstance = "uuid:" + UUID.randomUUID();
        var legacy = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", unknownVersionInstance, null, "Legacy record")), null);
        assertEquals(201, legacy.statusCode(), legacy.body());
        UUID legacyId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?",
            UUID.class, unknownVersionInstance);
        jdbcTemplate.update("UPDATE submissions SET form_version_id = NULL WHERE id = ?",
            legacyId);
        var amendment = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(legacyId, targetVersion, "AMENDMENT", null,
                "m3d4a-legacy-" + UUID.randomUUID()), null);
        assertEquals(201, amendment.statusCode(), amendment.body());
        String amendmentId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(amendment.body()).get("id").asText();
        var deniedLegacy = sendM3("GET", projectBase + "/record-work-items/" +
            amendmentId + "/typed-mapping-authority", null, null);
        assertEquals(200, deniedLegacy.statusCode(), deniedLegacy.body());
        var legacyJson = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(deniedLegacy.body());
        assertEquals("DENIED_HISTORICAL_SCHEMA_UNAVAILABLE",
            legacyJson.get("state").asText());
        assertTrue(legacyJson.get("sourceXFormSha256").isNull());
        assertFalse(legacyJson.get("canTransfer").asBoolean());
    }

    @Test
    void m3d4aUnauthorizedOrMissingWorkDoesNotDiscloseMappingMetadata() throws Exception {
        var missing = sendM3("GET", projectBase + "/record-work-items/" +
            UUID.randomUUID() + "/typed-mapping-authority", null, null);
        assertEquals(404, missing.statusCode());

        UUID targetVersion = m3VersionTwo();
        String originalInstance = "uuid:" + UUID.randomUUID();
        var initial = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", originalInstance, null, "Private mapping")), null);
        assertEquals(201, initial.statusCode(), initial.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, originalInstance);
        var work = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "AMENDMENT", null,
                "m3d4a-owner-" + UUID.randomUUID()), null);
        assertEquals(201, work.statusCode(), work.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(work.body()).get("id").asText();

        UUID other = ensureAppUser("m3d4a_other_enumerator", "synthetic-credential-only");
        UUID owner = ensureFixtureOwner();
        UUID form = jdbcTemplate.queryForObject(
            "SELECT id FROM xforms WHERE project_id = ? AND xmlns = ?",
            UUID.class, TEST_PROJECT_ID, TEST_FORM_XMLNS);
        ensureAppUserAssignment(other, owner, form);
        String alternateAuth = "Basic " + Base64.getEncoder().encodeToString(
            "m3d4a_other_enumerator:synthetic-credential-only"
                .getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(localUri(projectBase +
                "/record-work-items/" + workId + "/typed-mapping-authority"))
            .header("Authorization", alternateAuth).GET().build();
        var forbidden = client.send(request,
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(404, forbidden.statusCode());
        assertFalse(forbidden.body().contains("sourceXmlSha256"));
    }

    private String m3d4bReviewerUrl(String workId) {
        return "http://127.0.0.1:" + port + "/api/projects/" + TEST_PROJECT_ID
            + "/record-work-items/" + workId + "/typed-review-eligibility";
    }

    private String m3d4bReviewerToken() {
        UUID owner = ensureFixtureOwner();
        String reviewer = "m3d4b_independent_web_reviewer";
        String email = "m3d4b-reviewer@example.test";
        List<UUID> known = jdbcTemplate.query(
            "SELECT id FROM users WHERE username = ?",
            (rs, idx) -> rs.getObject("id", UUID.class), reviewer);
        UUID reviewerId = known.isEmpty() ? UUID.randomUUID() : known.get(0);
        if (known.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO users
                  (id, username, email, password_hash, first_name, last_name,
                   is_active, is_verified, failed_login_attempts,
                   created_at, updated_at)
                VALUES (?, ?, ?, ?, 'Independent', 'Reviewer',
                        TRUE, TRUE, 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, reviewerId, reviewer, email, passwordEncoder.encode(
                    "reviewer-test-fixture-only-password"));
        } else {
            jdbcTemplate.update("""
                UPDATE users SET is_active = TRUE, is_verified = TRUE,
                    email = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?
                """, email, reviewerId);
        }
        List<UUID> roleIds = jdbcTemplate.query(
            "SELECT id FROM roles WHERE name = 'PROJECT_MANAGER'",
            (rs, idx) -> rs.getObject("id", UUID.class));
        UUID roleId = roleIds.isEmpty() ? UUID.randomUUID() : roleIds.get(0);
        if (roleIds.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO roles (id, name, display_name, is_system, is_active,
                                   created_at, updated_at)
                VALUES (?, 'PROJECT_MANAGER', 'Project manager', TRUE, TRUE,
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, roleId);
        }
        List<UUID> memberships = jdbcTemplate.query("""
                SELECT id FROM project_members
                WHERE project_id = ? AND user_id = ? AND role_id = ?
                """, (rs, idx) -> rs.getObject("id", UUID.class),
                TEST_PROJECT_ID, reviewerId, roleId);
        if (memberships.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO project_members
                (id, project_id, user_id, role_id, assigned_by, is_active,
                 created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), TEST_PROJECT_ID, reviewerId, roleId, owner);
        } else {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE, updated_at = CURRENT_TIMESTAMP
                WHERE id = ?
                """, memberships.get(0));
        }
        // The existing UserRepository JWT lookup INNER JOIN FETCHes both
        // global user_roles and role_permissions. Supply a harmless synthetic
        // login role+permission as fixture data, separate from the authoritative
        // project_members PROJECT_MANAGER reviewer eligibility check.
        String authRole = "M3D4B1_TEST_LOGIN_ROLE";
        List<UUID> authRoles = jdbcTemplate.query(
            "SELECT id FROM roles WHERE name = ?",
            (rs, idx) -> rs.getObject("id", UUID.class), authRole);
        UUID authRoleId = authRoles.isEmpty() ? UUID.randomUUID() : authRoles.get(0);
        if (authRoles.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO roles
                (id, name, display_name, is_system, is_active, created_at, updated_at)
                VALUES (?, ?, 'Synthetic test login role', FALSE, TRUE,
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, authRoleId, authRole);
        }
        String authPermission = "M3D4B1_TEST_LOGIN_PERMISSION";
        List<UUID> permissions = jdbcTemplate.query(
            "SELECT id FROM permissions WHERE name = ?",
            (rs, idx) -> rs.getObject("id", UUID.class), authPermission);
        UUID permissionId = permissions.isEmpty() ? UUID.randomUUID() : permissions.get(0);
        if (permissions.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO permissions
                (id, name, display_name, resource, action, is_system, is_active,
                 created_at, updated_at)
                VALUES (?, ?, 'Synthetic login fixture', 'test', 'read', FALSE,
                        TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, permissionId, authPermission);
        }
        Integer permissionAssigned = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM role_permissions WHERE role_id = ? AND permission_id = ?
            """, Integer.class, authRoleId, permissionId);
        if (permissionAssigned == 0) {
            jdbcTemplate.update("INSERT INTO role_permissions (role_id, permission_id) VALUES (?, ?)",
                authRoleId, permissionId);
        }
        Integer globalRoleAssigned = jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM user_roles WHERE user_id = ? AND role_id = ?
                AND project_id IS NULL
            """, Integer.class, reviewerId, authRoleId);
        if (globalRoleAssigned == 0) {
            jdbcTemplate.update("""
                INSERT INTO user_roles (id, user_id, role_id, project_id, assigned_by)
                VALUES (?, ?, ?, NULL, ?)
                """, UUID.randomUUID(), reviewerId, authRoleId, owner);
        }
        // Signed by this isolated integration test's actual JWT service. The
        // request still traverses the production JWT filter and database policy.
        return "Bearer " + jwtService.generateToken(
            userDetailsService.loadUserByUsername(reviewer));
    }

    private HttpResponse<String> m3d4bReviewerGet(String url, String bearer)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(localUri(url))
            .timeout(Duration.ofSeconds(20)).GET();
        if (bearer != null) request.header("Authorization", bearer);
        return client.send(request.build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    @Test
    void m3d4bWebReviewerEligibilityUsesCurrentProjectMembershipNotMobileLogin() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String sourceInstance = "uuid:" + UUID.randomUUID();
        var first = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", sourceInstance, null, "Reviewer fixture")), null);
        assertEquals(201, first.statusCode(), first.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, sourceInstance);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "AMENDMENT", null,
                "m3d4b-review-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();
        String url = m3d4bReviewerUrl(workId);

        // No public anonymous or mobile Basic endpoint can mint or even
        // request independent reviewer eligibility.
        var anonymous = m3d4bReviewerGet(url, null);
        assertTrue(anonymous.statusCode() == 401 || anonymous.statusCode() == 403);
        var enumerator = m3d4bReviewerGet(url, authorization);
        assertTrue(enumerator.statusCode() == 401 || enumerator.statusCode() == 403);

        String reviewerBearer = m3d4bReviewerToken();
        var eligible = m3d4bReviewerGet(url, reviewerBearer);
        assertEquals(200, eligible.statusCode(), eligible.body());
        var data = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(eligible.body());
        assertEquals("ELIGIBLE_TO_REQUEST_REVIEW_ONLY", data.get("state").asText());
        assertTrue(data.get("eligibleToRequestIndependentReview").asBoolean());
        assertFalse(data.get("canApproveMapping").asBoolean());
        assertFalse(data.get("canTransfer").asBoolean());
        assertFalse(data.get("canSubmit").asBoolean());
        assertFalse(eligible.body().contains("Reviewer fixture"));
        assertFalse(eligible.body().contains("<data"));

        UUID reviewerId = jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE username = 'm3d4b_independent_web_reviewer'",
            UUID.class);
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, reviewerId);
            var revoked = m3d4bReviewerGet(url, reviewerBearer);
            assertEquals(404, revoked.statusCode(),
                "A still-valid JWT must not survive project-role revocation");
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, reviewerId);
        }

        // No POST approval endpoint is introduced by this slice.
        var issue = HttpRequest.newBuilder(localUri(url))
            .header("Authorization", reviewerBearer)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"approvedPaths\":[\"/data/name\"]}"))
            .build();
        var issueResponse = client.send(issue,
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertTrue(issueResponse.statusCode() == 404 ||
            issueResponse.statusCode() == 405);
    }

    @Test
    void m3d4bFollowUpIsNotEligibleForHistoricalMappingReview() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String sourceInstance = "uuid:" + UUID.randomUUID();
        var first = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", sourceInstance, null, "Independent visit")), null);
        assertEquals(201, first.statusCode(), first.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?", UUID.class, sourceInstance);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "FOLLOW_UP",
                "visit-" + UUID.randomUUID(), "m3d4b-follow-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();
        String token = m3d4bReviewerToken();
        var response = m3d4bReviewerGet(m3d4bReviewerUrl(workId), token);
        assertEquals(404, response.statusCode());
    }

    private String m3d4b2Endpoint(String workId) {
        return "http://127.0.0.1:" + port + "/api/projects/" + TEST_PROJECT_ID +
            "/record-work-items/" + workId + "/typed-review-recommendations";
    }

    private HttpResponse<String> m3d4b2Post(
            String endpoint, String auth, String body) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(localUri(endpoint))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json");
        if (auth != null) req.header("Authorization", auth);
        return client.send(req.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private com.fasterxml.jackson.databind.node.ObjectNode m3d4b2Request(
            com.fasterxml.jackson.databind.JsonNode ctx, String key, String reason,
            String path, String disposition) {
        var json = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        json.put("clientRequestId", key);
        json.put("reasonCode", reason);
        json.putObject("fieldDecisions").put(path, disposition);
        json.put("sourceXmlSha256", ctx.get("sourceXmlSha256").asText());
        json.put("sourceXFormSha256", ctx.get("sourceXFormSha256").asText());
        json.put("targetXFormSha256", ctx.get("targetXFormSha256").asText());
        return json;
    }

    @Test
    void m3d4b2ReviewerRecommendationsAreImmutableAndDoNotGrantTransfers() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String originalInstance = "uuid:" + UUID.randomUUID();
        var first = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", originalInstance, null,
                "M3D4B2 SYNTHETIC PRIVATE HOUSEHOLD ANSWER")), null);
        assertEquals(201, first.statusCode(), first.body());
        UUID original = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?",
            UUID.class, originalInstance);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(original, targetVersion, "AMENDMENT", null,
                "m3d4b2-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();
        String endpoint = m3d4b2Endpoint(workId);
        String reviewerToken = m3d4bReviewerToken();

        var contextResponse = m3d4bReviewerGet(endpoint + "/context", reviewerToken);
        assertEquals(200, contextResponse.statusCode(), contextResponse.body());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var ctx = mapper.readTree(contextResponse.body());
        assertEquals("REVIEW_RECOMMENDATION_ONLY", ctx.get("state").asText());
        assertEquals(originalInstance, ctx.get("sourceInstanceId").asText());
        assertTrue(ctx.get("sourceXmlSha256").asText().matches("[0-9a-f]{64}"));
        assertTrue(ctx.get("sourceXFormSha256").asText().matches("[0-9a-f]{64}"));
        assertTrue(ctx.get("targetXFormSha256").asText().matches("[0-9a-f]{64}"));
        assertFalse(ctx.get("canApproveMapping").asBoolean());
        assertFalse(ctx.get("canTransfer").asBoolean());
        assertFalse(ctx.get("canSubmit").asBoolean());
        assertFalse(contextResponse.body().contains("SYNTHETIC PRIVATE HOUSEHOLD ANSWER"));
        assertFalse(contextResponse.body().contains("<data"));

        String key = "review-" + UUID.randomUUID();
        var body = m3d4b2Request(ctx, key, "EXPLICIT_RULE_REVIEW_NEEDED",
            "/data/name", "ESCALATE_FOR_RULE_REVIEW");
        var recorded = m3d4b2Post(endpoint, reviewerToken, body.toString());
        assertEquals(201, recorded.statusCode(), recorded.body());
        var receipt = mapper.readTree(recorded.body());
        assertEquals("RECORDED_NON_AUTHORITATIVE", receipt.get("state").asText());
        assertEquals(1, receipt.get("reviewedPathCount").asInt());
        assertFalse(receipt.get("canApproveMapping").asBoolean());
        assertFalse(receipt.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(receipt.get("canTransfer").asBoolean());
        assertFalse(receipt.get("canSubmit").asBoolean());
        assertTrue(receipt.get("evidenceSha256").asText().matches("[0-9a-f]{64}"));
        assertFalse(recorded.body().contains("SYNTHETIC PRIVATE HOUSEHOLD ANSWER"));

        var replay = m3d4b2Post(endpoint, reviewerToken, body.toString());
        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals(receipt.get("recommendationId").asText(),
            mapper.readTree(replay.body()).get("recommendationId").asText());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_recommendations
            WHERE work_item_id = ? AND client_request_id = ?
            """, Integer.class, UUID.fromString(workId), key));
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_fields f
            JOIN typed_mapping_review_recommendations r ON r.id = f.recommendation_id
            WHERE r.work_item_id = ? AND f.target_path = '/data/name'
              AND f.disposition = 'ESCALATE_FOR_RULE_REVIEW'
            """, Integer.class, UUID.fromString(workId)));

        var changed = m3d4b2Request(ctx, key, "DO_NOT_TRANSFER",
            "/data/name", "LEAVE_EMPTY");
        var conflict = m3d4b2Post(endpoint, reviewerToken, changed.toString());
        assertEquals(409, conflict.statusCode(), conflict.body());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_recommendations
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(workId)));

        var drift = m3d4b2Request(ctx, "stale-" + UUID.randomUUID(),
            "REENTER_REQUIRED", "/data/name", "REENTER");
        drift.put("sourceXmlSha256", "f".repeat(64));
        var rejected = m3d4b2Post(endpoint, reviewerToken, drift.toString());
        assertEquals(409, rejected.statusCode(), rejected.body());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_recommendations
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(workId)));

        // A reviewer can add a few append-only corrections, but cannot
        // exhaust the database by rotating valid idempotency request keys.
        for (int n = 0; n < 9; n++) {
            var additional = m3d4b2Request(ctx,
                "bounded-" + UUID.randomUUID() + "-" + n,
                "REENTER_REQUIRED", "/data/name", "REENTER");
            var stored = m3d4b2Post(endpoint, reviewerToken, additional.toString());
            assertEquals(201, stored.statusCode(), stored.body());
        }
        var overflow = m3d4b2Request(ctx,
            "overflow-" + UUID.randomUUID(),
            "REENTER_REQUIRED", "/data/name", "REENTER");
        var tooMany = m3d4b2Post(endpoint, reviewerToken, overflow.toString());
        assertEquals(409, tooMany.statusCode(), tooMany.body());
        assertEquals(10, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_recommendations
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(workId)));
    }

    @Test
    void m3d4b2RejectsUnknownPathsAndRevokedReviewerWithoutWritingEvidence()
            throws Exception {
        UUID targetVersion = m3VersionTwo();
        String originalInstance = "uuid:" + UUID.randomUUID();
        var first = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", originalInstance, null, "Review restrictions")), null);
        assertEquals(201, first.statusCode(), first.body());
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?",
            UUID.class, originalInstance);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "AMENDMENT", null,
                "m3d4b2-deny-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();
        String endpoint = m3d4b2Endpoint(workId);
        String token = m3d4bReviewerToken();
        var ctxResponse = m3d4bReviewerGet(endpoint + "/context", token);
        assertEquals(200, ctxResponse.statusCode(), ctxResponse.body());
        var ctx = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(ctxResponse.body());
        String requestKey = "deny-" + UUID.randomUUID();

        var unsafe = m3d4b2Request(ctx, requestKey,
            "REENTER_REQUIRED", "/data/../private", "REENTER");
        var invalid = m3d4b2Post(endpoint, token, unsafe.toString());
        assertEquals(400, invalid.statusCode());
        var fakeRule = m3d4b2Request(ctx, requestKey,
            "EXPLICIT_RULE_REVIEW_NEEDED", "/data/name", "APPROVE_TRANSFER");
        var forbiddenRule = m3d4b2Post(endpoint, token, fakeRule.toString());
        assertEquals(400, forbiddenRule.statusCode());
        var unauthorized = m3d4b2Post(endpoint, authorization,
            m3d4b2Request(ctx, requestKey, "REENTER_REQUIRED",
                "/data/name", "REENTER").toString());
        assertTrue(unauthorized.statusCode() == 401 ||
            unauthorized.statusCode() == 403);
        var noToken = m3d4b2Post(endpoint, null,
            m3d4b2Request(ctx, requestKey, "REENTER_REQUIRED",
                "/data/name", "REENTER").toString());
        assertTrue(noToken.statusCode() == 401 || noToken.statusCode() == 403);

        UUID reviewerId = jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE username = 'm3d4b_independent_web_reviewer'",
            UUID.class);
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, reviewerId);
            var revoked = m3d4b2Post(endpoint, token,
                m3d4b2Request(ctx, requestKey, "REENTER_REQUIRED",
                    "/data/name", "REENTER").toString());
            assertEquals(404, revoked.statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, reviewerId);
        }
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_recommendations
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(workId)));

        var visit = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(sourceId, targetVersion, "FOLLOW_UP",
                "visit-" + UUID.randomUUID(), "m3d4b2-follow-" + UUID.randomUUID()), null);
        assertEquals(201, visit.statusCode(), visit.body());
        String visitId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(visit.body()).get("id").asText();
        var followContext = m3d4bReviewerGet(
            m3d4b2Endpoint(visitId) + "/context", token);
        assertEquals(404, followContext.statusCode());
    }

    private String m3d4b2bFinalSignerToken() {
        // Creates the benign JWT-login role+permission from previous synthetic
        // fixture, which is distinct from project-admin reviewer authorization.
        m3d4bReviewerToken();
        String name = "m3d4b2b_final_web_authorizer";
        String email = "m3d4b2b-final-signer@example.test";
        UUID owner = ensureFixtureOwner();
        List<UUID> known = jdbcTemplate.query(
            "SELECT id FROM users WHERE username = ?",
            (rs, idx) -> rs.getObject("id", UUID.class), name);
        UUID signer = known.isEmpty() ? UUID.randomUUID() : known.get(0);
        if (known.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO users (id, username, email, password_hash,
                   first_name, last_name, is_active, is_verified,
                   failed_login_attempts, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'Final', 'Authorizer', TRUE, TRUE, 0,
                   CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, signer, name, email,
                passwordEncoder.encode("final-signer-synthetic-test-only"));
        } else {
            jdbcTemplate.update("""
                UPDATE users SET is_active = TRUE, is_verified = TRUE,
                    email = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?
                """, email, signer);
        }
        UUID role = jdbcTemplate.query("""
                SELECT id FROM roles WHERE name = 'M3D4B1_TEST_LOGIN_ROLE'
                """, (rs, idx) -> rs.getObject("id", UUID.class)).get(0);
        Integer hasLoginRole = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM user_roles
                WHERE user_id = ? AND role_id = ? AND project_id IS NULL
                """, Integer.class, signer, role);
        if (hasLoginRole == null || hasLoginRole == 0) {
            jdbcTemplate.update("""
                INSERT INTO user_roles (id, user_id, role_id, assigned_by)
                VALUES (?, ?, ?, ?)
                """, UUID.randomUUID(), signer, role, owner);
        }
        List<UUID> projectAdminRoles = jdbcTemplate.query("""
                SELECT id FROM roles WHERE name = 'PROJECT_ADMIN'
                """, (rs, idx) -> rs.getObject("id", UUID.class));
        UUID adminRole = projectAdminRoles.isEmpty() ?
            UUID.randomUUID() : projectAdminRoles.get(0);
        if (projectAdminRoles.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO roles (id, name, display_name, is_system, is_active,
                                   created_at, updated_at)
                VALUES (?, 'PROJECT_ADMIN', 'Project administrator', TRUE, TRUE,
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, adminRole);
        }
        var memberships = jdbcTemplate.query("""
                SELECT id FROM project_members
                WHERE project_id = ? AND user_id = ? AND role_id = ?
                """, (rs, idx) -> rs.getObject("id", UUID.class),
                TEST_PROJECT_ID, signer, adminRole);
        if (memberships.isEmpty()) {
            jdbcTemplate.update("""
                INSERT INTO project_members
                  (id, project_id, user_id, role_id, assigned_by,
                   is_active, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, TRUE,
                   CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), TEST_PROJECT_ID, signer, adminRole, owner);
        } else {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE,
                    updated_at = CURRENT_TIMESTAMP WHERE id = ?
                """, memberships.get(0));
        }
        return "Bearer " + jwtService.generateToken(
            userDetailsService.loadUserByUsername(name));
    }

    private record M3D4B2BFixture(
        String workId, String recommendationId,
        String recommendationSha256, String originalInstanceId,
        String reviewerToken, String signerToken) { }

    private M3D4B2BFixture m3d4b2bFixture() throws Exception {
        UUID targetVersion = m3VersionTwo();
        String sourceInstance = "uuid:" + UUID.randomUUID();
        var first = sendM3("POST", projectBase + "/submission",
            multipartM3(m3Xml("1", sourceInstance, null,
                "M3D4B2B NONDISCLOSABLE TEST ANSWER")), null);
        assertEquals(201, first.statusCode(), first.body());
        UUID original = jdbcTemplate.queryForObject(
            "SELECT id FROM submissions WHERE instance_id = ?",
            UUID.class, sourceInstance);
        var created = sendM3("POST", projectBase + "/record-work-items",
            m3CreateWork(original, targetVersion, "AMENDMENT", null,
                "m3d4b2b-" + UUID.randomUUID()), null);
        assertEquals(201, created.statusCode(), created.body());
        String workId = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(created.body()).get("id").asText();
        String reviewerToken = m3d4bReviewerToken();
        String signerToken = m3d4b2bFinalSignerToken();
        var contextResponse = m3d4bReviewerGet(
            m3d4b2Endpoint(workId) + "/context", reviewerToken);
        assertEquals(200, contextResponse.statusCode(), contextResponse.body());
        var ctx = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(contextResponse.body());
        var recommendation = m3d4b2Request(ctx,
            "m3d4b2b-recommend-" + UUID.randomUUID(), "EXPLICIT_RULE_REVIEW_NEEDED",
            "/data/name", "ESCALATE_FOR_RULE_REVIEW");
        var recorded = m3d4b2Post(
            m3d4b2Endpoint(workId), reviewerToken, recommendation.toString());
        assertEquals(201, recorded.statusCode(), recorded.body());
        var evidence = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(recorded.body());
        return new M3D4B2BFixture(workId,
            evidence.get("recommendationId").asText(),
            evidence.get("evidenceSha256").asText(), sourceInstance,
            reviewerToken, signerToken);
    }

    private String m3d4b2bUrl(M3D4B2BFixture f) {
        return "http://127.0.0.1:" + port + "/api/projects/" +
            TEST_PROJECT_ID + "/record-work-items/" + f.workId() +
            "/typed-review-final-denials/" + f.recommendationId();
    }

    @Test
    void m3d4b2bIndependentFinalAdminDenialIsIdempotentAndCannotGrant() throws Exception {
        M3D4B2BFixture f = m3d4b2bFixture();
        String endpoint = m3d4b2bUrl(f);
        var eligibility = m3d4bReviewerGet(
            endpoint + "/eligibility", f.signerToken());
        assertEquals(200, eligibility.statusCode(), eligibility.body());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var eligible = mapper.readTree(eligibility.body());
        assertEquals("ELIGIBLE_TO_DENY_ONLY", eligible.get("state").asText());
        assertEquals(f.recommendationSha256(),
            eligible.get("recommendationEvidenceSha256").asText());
        assertNotEquals(eligible.get("originalReviewerId").asText(),
            eligible.get("finalAuthorizerId").asText());
        assertFalse(eligible.get("canApproveMapping").asBoolean());
        assertFalse(eligible.get("canTransfer").asBoolean());
        assertFalse(eligible.get("canSubmit").asBoolean());
        assertFalse(eligibility.body().contains("NONDISCLOSABLE TEST ANSWER"));
        assertFalse(eligibility.body().contains("<data"));

        var payload = mapper.createObjectNode();
        payload.put("clientRequestId", "deny-" + UUID.randomUUID());
        payload.put("reasonCode", "SCHEMA_UNSAFE");
        payload.put("recommendationEvidenceSha256", f.recommendationSha256());
        var denied = m3d4b2Post(endpoint, f.signerToken(), payload.toString());
        assertEquals(201, denied.statusCode(), denied.body());
        var receipt = mapper.readTree(denied.body());
        assertEquals("DENIED_NO_MAPPING_GRANT", receipt.get("state").asText());
        assertFalse(receipt.get("canApproveMapping").asBoolean());
        assertFalse(receipt.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(receipt.get("canTransfer").asBoolean());
        assertFalse(receipt.get("canSubmit").asBoolean());
        assertTrue(receipt.get("denialEvidenceSha256").asText().matches("[0-9a-f]{64}"));

        var replay = m3d4b2Post(endpoint, f.signerToken(), payload.toString());
        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals(receipt.get("denialId").asText(),
            mapper.readTree(replay.body()).get("denialId").asText());

        var changed = payload.deepCopy();
        changed.put("reasonCode", "CONSENT_UNCLEAR");
        assertEquals(409, m3d4b2Post(
            endpoint, f.signerToken(), changed.toString()).statusCode());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_final_denials
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(f.workId())));
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_review_recommendations
            WHERE id = ?
            """, Integer.class, UUID.fromString(f.recommendationId())));
    }

    @Test
    void m3d4b2bSelfDenialAndMobilePrincipalCannotBecomeFinalAuthorizer()
            throws Exception {
        M3D4B2BFixture f = m3d4b2bFixture();
        String endpoint = m3d4b2bUrl(f);
        var reviewerAsSigner = m3d4bReviewerGet(
            endpoint + "/eligibility", f.reviewerToken());
        assertTrue(reviewerAsSigner.statusCode() == 404 ||
            reviewerAsSigner.statusCode() == 409);
        var enumerator = m3d4bReviewerGet(endpoint + "/eligibility", authorization);
        assertTrue(enumerator.statusCode() == 401 ||
            enumerator.statusCode() == 403);
        var anonymous = m3d4bReviewerGet(endpoint + "/eligibility", null);
        assertTrue(anonymous.statusCode() == 401 ||
            anonymous.statusCode() == 403);

        // The signer qualifies as a project admin, but cannot deny a
        // recommendation that the same signer wrote under their own JWT.
        var context = m3d4bReviewerGet(
            m3d4b2Endpoint(f.workId()) + "/context", f.signerToken());
        assertEquals(200, context.statusCode(), context.body());
        var ctx = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(context.body());
        var ownRecommendation = m3d4b2Post(m3d4b2Endpoint(f.workId()),
            f.signerToken(), m3d4b2Request(ctx,
                "signer-written-" + UUID.randomUUID(), "REENTER_REQUIRED",
                "/data/name", "REENTER").toString());
        assertEquals(201, ownRecommendation.statusCode(), ownRecommendation.body());
        var own = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(ownRecommendation.body());
        String ownUrl = endpoint.substring(0, endpoint.lastIndexOf('/') + 1) +
            own.get("recommendationId").asText() + "/eligibility";
        var cannotSignOwn = m3d4bReviewerGet(ownUrl, f.signerToken());
        assertEquals(409, cannotSignOwn.statusCode());
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_final_denials
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(f.workId())));
    }

    @Test
    void m3d4b2bRevokedFinalAuthorizerAndChangedEvidenceFailClosed()
            throws Exception {
        M3D4B2BFixture f = m3d4b2bFixture();
        String endpoint = m3d4b2bUrl(f);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var payload = mapper.createObjectNode();
        payload.put("clientRequestId", "reject-" + UUID.randomUUID());
        payload.put("reasonCode", "POLICY_NOT_SATISFIED");
        payload.put("recommendationEvidenceSha256", "f".repeat(64));
        assertEquals(409, m3d4b2Post(endpoint,
            f.signerToken(), payload.toString()).statusCode());
        payload.put("recommendationEvidenceSha256", f.recommendationSha256());
        payload.put("reasonCode", "APPROVE_TRANSFER");
        assertEquals(400, m3d4b2Post(endpoint,
            f.signerToken(), payload.toString()).statusCode());
        payload.put("reasonCode", "POLICY_NOT_SATISFIED");

        UUID signer = jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE username = 'm3d4b2b_final_web_authorizer'",
            UUID.class);
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, signer);
            assertEquals(404, m3d4b2Post(
                endpoint, f.signerToken(), payload.toString()).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, signer);
        }
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_final_denials
            WHERE work_item_id = ?
            """, Integer.class, UUID.fromString(f.workId())));
    }

    private String m3d4b2b2aPolicyUrl(M3D4B2BFixture fixture) {
        return "http://127.0.0.1:" + port + "/api/projects/" +
            TEST_PROJECT_ID + "/record-work-items/" + fixture.workId() +
            "/typed-rule-candidates/" + fixture.recommendationId();
    }

    @Test
    void m3d4b2b2aIndependentSignerSeesStaticCandidateButNoMigrationGrant()
            throws Exception {
        var fixture = m3d4b2bFixture();
        String url = m3d4b2b2aPolicyUrl(fixture);
        var response = m3d4bReviewerGet(url, fixture.signerToken());
        assertEquals(200, response.statusCode(), response.body());
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(response.body());
        assertEquals("ADVISORY_STATIC_FIELD_REVIEW_ONLY_NO_GRANT",
            json.get("state").asText());
        assertEquals(fixture.recommendationId(),
            json.get("recommendationId").asText());
        assertEquals(fixture.recommendationSha256(),
            json.get("recommendationEvidenceSha256").asText());
        assertNotEquals(json.get("originatingReviewerId").asText(),
            json.get("independentSignerId").asText());
        assertEquals(1, json.get("fields").size());
        assertEquals("/data/name", json.get("fields").get(0)
            .get("targetPath").asText());
        assertEquals("STATIC_SAME_PATH_TYPE_CANDIDATE_ONLY",
            json.get("fields").get(0).get("state").asText());
        assertFalse(json.get("canApproveMapping").asBoolean());
        assertFalse(json.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(json.get("canIssueGrant").asBoolean());
        assertFalse(json.get("canTransfer").asBoolean());
        assertFalse(json.get("canSubmit").asBoolean());
        assertFalse(response.body().contains("NONDISCLOSABLE TEST ANSWER"));
        assertFalse(response.body().contains("<data"));

        var reviewerSelf = m3d4bReviewerGet(url, fixture.reviewerToken());
        assertTrue(reviewerSelf.statusCode() == 404 ||
            reviewerSelf.statusCode() == 409);
        var mobile = m3d4bReviewerGet(url, authorization);
        assertTrue(mobile.statusCode() == 401 || mobile.statusCode() == 403);
        var unauthenticated = m3d4bReviewerGet(url, null);
        assertTrue(unauthenticated.statusCode() == 401 ||
            unauthenticated.statusCode() == 403);

        // This GET-only endpoint MUST NOT accept a request to issue grants.
        var issue = m3d4b2Post(url, fixture.signerToken(),
            "{\"canTransfer\":true,\"approvedPaths\":[\"/data/name\"]}");
        assertTrue(issue.statusCode() == 404 || issue.statusCode() == 405,
            "Static field inspector is not a grant issuer");
    }

    @Test
    void m3d4b2b2aTamperedFieldReviewAndIndependentFinalDenialVetoPolicy()
            throws Exception {
        var f = m3d4b2bFixture();
        String url = m3d4b2b2aPolicyUrl(f);
        UUID recommendation = UUID.fromString(f.recommendationId());
        try {
            jdbcTemplate.update("""
                UPDATE typed_mapping_review_fields SET disposition = 'REENTER'
                WHERE recommendation_id = ? AND target_path = '/data/name'
                """, recommendation);
            var tampered = m3d4bReviewerGet(url, f.signerToken());
            assertEquals(409, tampered.statusCode(),
                "A changed field recommendation must not pass evidence rehashing");
        } finally {
            jdbcTemplate.update("""
                UPDATE typed_mapping_review_fields
                SET disposition = 'ESCALATE_FOR_RULE_REVIEW'
                WHERE recommendation_id = ? AND target_path = '/data/name'
                """, recommendation);
        }
        assertEquals(200, m3d4bReviewerGet(
            url, f.signerToken()).statusCode());

        var denial = new com.fasterxml.jackson.databind.ObjectMapper()
            .createObjectNode();
        denial.put("clientRequestId", "policy-veto-" + UUID.randomUUID());
        denial.put("reasonCode", "SCHEMA_UNSAFE");
        denial.put("recommendationEvidenceSha256", f.recommendationSha256());
        var rejected = m3d4b2Post(m3d4b2bUrl(f),
            f.signerToken(), denial.toString());
        assertEquals(201, rejected.statusCode(), rejected.body());
        assertEquals(409, m3d4bReviewerGet(
            url, f.signerToken()).statusCode(),
            "Previously recorded independent denial must veto policy inspection");
    }

    private String m3d4b2b2bNativeUrl(M3D4B2BFixture f) {
        return "http://127.0.0.1:" + port + "/api/projects/" +
            TEST_PROJECT_ID + "/record-work-items/" + f.workId() +
            "/typed-native-candidates/" + f.recommendationId();
    }

    @Test
    void m3d4b2b2bIndependentSignerSeesOnlyNativeSchemaEvidence()
            throws Exception {
        var f = m3d4b2bFixture();
        String url = m3d4b2b2bNativeUrl(f);
        var authorized = m3d4bReviewerGet(url, f.signerToken());
        assertEquals(200, authorized.statusCode(), authorized.body());
        var result = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(authorized.body());
        assertEquals("ADVISORY_NATIVE_SCHEMA_PROOF_ONLY_NO_GRANT",
            result.get("state").asText());
        assertEquals(f.recommendationId(), result.get("recommendationId").asText());
        assertNotEquals(result.get("originatingReviewerId").asText(),
            result.get("independentSignerId").asText());
        assertEquals(1, result.get("fields").size());
        assertEquals("/data/name", result.get("fields").get(0)
            .get("targetPath").asText());
        assertTrue(result.get("fields").get(0).get("state").asText().matches(
            "(NATIVE_SAME_PATH_TYPE_CANDIDATE_ONLY|BLOCKED_NATIVE_.*|BLOCKED_STATIC_.*)"));
        assertFalse(result.get("canApproveMapping").asBoolean());
        assertFalse(result.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(result.get("canIssueGrant").asBoolean());
        assertFalse(result.get("canTransfer").asBoolean());
        assertFalse(result.get("canFinalize").asBoolean());
        assertFalse(result.get("canSubmit").asBoolean());
        assertFalse(result.get("fields").get(0)
            .get("canReadHistoricalAnswers").asBoolean());
        assertFalse(result.get("fields").get(0).get("canTransfer").asBoolean());
        assertFalse(authorized.body().contains("NONDISCLOSABLE TEST ANSWER"));
        assertFalse(authorized.body().contains("<data"));
        assertFalse(authorized.body().contains("<h:html"));

        var reviewer = m3d4bReviewerGet(url, f.reviewerToken());
        assertTrue(reviewer.statusCode() == 404 || reviewer.statusCode() == 409);
        var mobile = m3d4bReviewerGet(url, authorization);
        assertTrue(mobile.statusCode() == 401 || mobile.statusCode() == 403);
        var anonymous = m3d4bReviewerGet(url, null);
        assertTrue(anonymous.statusCode() == 401 || anonymous.statusCode() == 403);
        var noIssue = m3d4b2Post(url, f.signerToken(),
            "{\"canIssueGrant\":true,\"canTransfer\":true}");
        assertTrue(noIssue.statusCode() == 404 || noIssue.statusCode() == 405);
    }

    // Direct invocation of this internal service has no servlet request
    // security context. Use the real JWT authentication filter with the
    // fixture's actual signed token, and restore the caller's context even
    // on denial. Do not fabricate a privileged principal or bypass policy.
    private org.odk.platform.service.ExplicitMappingAuthorizationContextService.Candidate
            inspectExplicitAuthorizationAsWebUser(UUID project, UUID work, UUID recommendation,
                    String auth, org.odk.platform.service.ExplicitMappingConsentEvidenceService.Scope scope)
                    throws Exception {
        return withWebAuthentication(auth, () -> explicitAuthorizationContext.inspect(
                project, work, recommendation, auth, scope));
    }

    private <T> T withMobileAuthentication(String auth, java.util.function.Supplier<T> operation)
            throws Exception {
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var request = new org.springframework.mock.web.MockHttpServletRequest("GET", "/v1/mobile-scope-test");
        request.addHeader("Authorization", auth);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var result = new java.util.concurrent.atomic.AtomicReference<T>();
        try {
            org.springframework.security.core.context.SecurityContextHolder.setContext(
                    org.springframework.security.core.context.SecurityContextHolder.createEmptyContext());
            new OpenRosaBasicAuthFilter((UserDetailsServiceImpl) userDetailsService, passwordEncoder)
                    .doFilter(request, response, (req, res) -> result.set(operation.get()));
            return java.util.Objects.requireNonNull(result.get());
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(previous);
        }
    }

    private <T> T withWebAuthentication(String auth, java.util.function.Supplier<T> operation)
            throws Exception {
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        if (auth != null) request.addHeader("Authorization", auth);
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        var result = new java.util.concurrent.atomic.AtomicReference<T>();
        try {
            org.springframework.security.core.context.SecurityContextHolder.setContext(
                    org.springframework.security.core.context.SecurityContextHolder.createEmptyContext());
            new JwtAuthenticationFilter(jwtService, userDetailsService).doFilter(request, response,
                    (req, res) -> result.set(operation.get()));
            return java.util.Objects.requireNonNull(result.get(), "Internal inspection did not execute");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(previous);
        }
    }

    @Test
    void u06ExplicitInspectionReusesIndependentReviewerAndExactScope() throws Exception {
        exerciseExplicitConsumption(false, false, false);
    }

    @Test
    void u06CommittedMobileV2ConsumptionExcludesCompetingV1() throws Exception {
        exerciseExplicitConsumption(true, false, false);
    }

    @Test
    void u06CommittedConsentWithdrawalExcludesCompetingMobileV2() throws Exception {
        exerciseExplicitConsumption(false, true, false);
    }

    @Test
    void u06CommittedKeyRevocationExcludesCompetingMobileV2() throws Exception {
        exerciseExplicitConsumption(false, false, true);
    }

    @Test
    void u06SyntheticCommittedExplicitAmendmentRecoversAfterLostAcknowledgement() throws Exception {
        exerciseExplicitConsumption(true,false,false,true);
    }

    private void exerciseExplicitConsumption(boolean mobileWins, boolean withdrawalWins,
                                             boolean keyRevocationWins) throws Exception {
        exerciseExplicitConsumption(mobileWins,withdrawalWins,keyRevocationWins,false);
    }

    /** Test-only native-device handshake. Only synthetic metadata/digests
     * cross the runner bridge. The actual package reaches the backend solely
     * through the authenticated exact multipart acceptance endpoint. */
    private void exerciseNativeExplicitDeviceBridge(
            org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            org.odk.platform.service.ExplicitMappingConsumptionService.Receipt receipt,
            java.security.PublicKey publicKey, UUID attemptId, String deliveryCommitment) throws Exception {
        var dir = java.nio.file.Path.of(java.util.Objects.requireNonNull(
                System.getProperty("u06.synthetic.device.bridge")));
        assertTrue(java.nio.file.Files.isDirectory(dir));
        System.out.println("U06_NATIVE_BACKEND_PHASE START");
        var mapping = envelope.scope().mapping();
        var identity = mapping.identity();
        UUID work = identity.workId();
        assertEquals(TEST_PROJECT_ID, identity.projectId());
        assertEquals("synthetic-test-only", envelope.scope().consent().verifierReference());
        assertEquals("MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY",
                withMobileAuthentication(authorization, () ->
                        mobileSignature.inspectCommittedV2(TEST_PROJECT_ID,work,envelope,receipt)).state());
        String sourceXForm = jdbcTemplate.queryForObject("""
                SELECT fv.xml_content FROM form_versions fv JOIN submissions s
                ON s.form_version_id=fv.id WHERE s.id=?
                """, String.class, identity.sourceSubmissionId());
        String targetXForm = jdbcTemplate.queryForObject(
                "SELECT xml_content FROM form_versions WHERE id=?",String.class,identity.targetFormVersionId());
        String original = jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?",
                String.class, identity.sourceSubmissionId());
        assertEquals(m3Xml("1",identity.sourceInstanceId(),null,"M3D4B2B NONDISCLOSABLE TEST ANSWER"),original);
        assertEquals(identity.sourceXmlSha256(), nativeFixtureSha(original.getBytes(StandardCharsets.UTF_8)));
        assertEquals(identity.sourceXFormSha256(), nativeFixtureSha(sourceXForm.getBytes(StandardCharsets.UTF_8)));
        assertEquals(identity.targetXFormSha256(), nativeFixtureSha(targetXForm.getBytes(StandardCharsets.UTF_8)));
        assertEquals(1,mapping.manifest().rules().size());
        assertEquals("/data/name",mapping.manifest().rules().get(0).sourcePath());
        assertEquals("/data/name",mapping.manifest().rules().get(0).targetPath());
        assertEquals("TEXT",mapping.manifest().rules().get(0).type().name());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var fixture = mapper.createObjectNode();
        fixture.put("mode","NATIVE_XML_ONLY");
        fixture.put("port",port);
        fixture.put("project",TEST_PROJECT_ID.toString());
        fixture.put("work",work.toString());
        fixture.put("source",identity.sourceSubmissionId().toString());
        fixture.put("target",identity.targetFormVersionId().toString());
        fixture.put("sourceInstance",identity.sourceInstanceId());
        fixture.put("sourceXmlSha256",identity.sourceXmlSha256());
        fixture.put("sourceXFormSha256",identity.sourceXFormSha256());
        fixture.put("targetXFormSha256",identity.targetXFormSha256());
        fixture.put("sourceXForm",sourceXForm);
        fixture.put("targetXForm",targetXForm);
        fixture.put("formId",TEST_FORM_XMLNS);
        fixture.put("targetVersion","2");
        fixture.put("actor",mapping.intendedActorId().toString());
        fixture.put("grant",identity.grantId().toString());
        fixture.put("recommendation",identity.recommendationId().toString());
        fixture.put("reviewer",identity.originalReviewerId().toString());
        fixture.put("signer",identity.finalSignerId().toString());
        fixture.put("recommendationSha256",identity.recommendationEvidenceSha256());
        fixture.put("signingKeyId",identity.signingKeyId());
        fixture.put("issuedAt",identity.issuedAt().getEpochSecond());
        fixture.put("notBefore",identity.notBefore().getEpochSecond());
        fixture.put("expiresAt",identity.expiresAt().getEpochSecond());
        fixture.put("endorsementSha256",mapping.endorsementSha256());
        fixture.put("consentEvidenceSha256",mapping.consentEvidenceSha256());
        fixture.put("consentExpiresAt",mapping.consentExpiresAt().getEpochSecond());
        var consent = envelope.scope().consent();
        fixture.put("subjectReferenceSha256",consent.subjectReferenceSha256());
        fixture.put("verificationEvidenceSha256",consent.verificationEvidenceSha256());
        fixture.put("verifierReference",consent.verifierReference());
        fixture.put("consentVerifiedAt",consent.verifiedAt().getEpochSecond());
        fixture.put("consentBindingExpiresAt",consent.expiresAt().getEpochSecond());
        fixture.put("signature",envelope.signatureBase64Url());
        fixture.put("publicKey",Base64.getEncoder().encodeToString(publicKey.getEncoded()));
        String envelopeSha = nativeFixtureSha(
                org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.canonicalBytes(envelope.scope()));
        String signatureSha = nativeFixtureSha(Base64.getUrlDecoder().decode(envelope.signatureBase64Url()));
        fixture.put("envelopeSha256",envelopeSha);
        fixture.put("signatureSha256",signatureSha);
        fixture.put("receiptId",receipt.receiptId().toString());
        fixture.put("requestId",receipt.requestId().toString());
        fixture.put("attemptId",attemptId.toString());
        fixture.put("deliveryCommitment",deliveryCommitment);
        fixture.put("syntheticBasic",authorization.substring("Basic ".length()));
        assertFalse(fixture.toString().contains("NONDISCLOSABLE TEST ANSWER"));
        assertFalse(fixture.toString().contains("synthetic edited answer"));
        nativeBridgePublish(dir,"fixture.json",fixture.toString());
        System.out.println("U06_NATIVE_BACKEND_PHASE FIXTURE_READY");
        // A device stage uses the genuine vault to choose its reserved instance
        // and computes byte inventory. Do not receive XML or trust a proposed
        // wire hash: independently frame all signed identity and inventory fields.
        var proposalPath = dir.resolve("proposal.json");
        long deadline = System.nanoTime()+Duration.ofMinutes(3).toNanos();
        while (!java.nio.file.Files.isRegularFile(proposalPath) && System.nanoTime()<deadline) Thread.sleep(100);
        assertTrue(java.nio.file.Files.isRegularFile(proposalPath),"Native device proposal missing");
        assertTrue(java.nio.file.Files.size(proposalPath)<=4096);
        var proposal = mapper.readTree(java.nio.file.Files.readString(proposalPath));
        var keys = new java.util.HashSet<String>();
        proposal.fieldNames().forEachRemaining(keys::add);
        assertEquals(java.util.Set.of("instanceId","attemptId","revision","xmlBytes","xmlSha256","wireSha256"),keys);
        assertEquals(attemptId.toString(),proposal.get("attemptId").asText());
        String newInstance = proposal.get("instanceId").asText();
        assertTrue(newInstance.startsWith("uuid:"));
        assertEquals(newInstance,"uuid:"+UUID.fromString(newInstance.substring(5)));
        assertNotEquals(identity.sourceInstanceId(),newInstance);
        assertTrue(proposal.get("revision").asText().matches("[0-9a-f]{64}"));
        assertTrue(proposal.get("xmlBytes").isIntegralNumber());
        int bytes = proposal.get("xmlBytes").asInt();
        String digest = proposal.get("xmlSha256").asText();
        assertTrue(bytes>0 && bytes<=2_099_970 && digest.matches("[0-9a-f]{64}"));
        var hash = MessageDigest.getInstance("SHA-256");
        for (String field : List.of("DC_PROTECTED_WIRE_V1",TEST_PROJECT_ID.toString(),
                mapping.intendedActorId().toString(),work.toString(),identity.sourceSubmissionId().toString(),
                identity.targetFormVersionId().toString(),attemptId.toString(),newInstance,"AMENDMENT",
                Integer.toString(bytes),digest,"0")) {
            byte[] encoded = field.getBytes(StandardCharsets.UTF_8);
            hash.update(java.nio.ByteBuffer.allocate(4).putInt(encoded.length).array());
            hash.update(encoded);
        }
        String wire = java.util.HexFormat.of().formatHex(hash.digest());
        assertEquals(wire,proposal.get("wireSha256").asText());
        System.out.println("U06_NATIVE_BACKEND_PHASE PROPOSAL_VERIFIED");
        assertTrue(java.time.Instant.now().isBefore(identity.expiresAt()),"Native grant expired before binding");
        assertEquals("MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY",
                withMobileAuthentication(authorization, () ->
                        mobileSignature.inspectCommittedV2(TEST_PROJECT_ID,work,envelope,receipt)).state());
        UUID formId = jdbcTemplate.queryForObject("SELECT form_id FROM submissions WHERE id=?",
                UUID.class,identity.sourceSubmissionId());
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM protected_submission_attempts WHERE work_item_id=?",Integer.class,work));
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,newInstance));
        // Exactly the existing disposable acceptance fixture's persisted
        // attempt setup, with the native inventory instead of handcrafted XML.
        assertEquals(1,jdbcTemplate.update("""
                INSERT INTO protected_submission_attempts
                (work_item_id, attempt_id, client_request_id, project_id, actor_id,
                 source_submission_id, target_form_version_id, form_id, instance_id, wire_sha256)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """,work,attemptId,UUID.randomUUID(),TEST_PROJECT_ID,mapping.intendedActorId(),
                identity.sourceSubmissionId(),identity.targetFormVersionId(),formId,newInstance,wire));
        var query = java.util.Map.of("receiptId",receipt.receiptId().toString(),
                "requestId",receipt.requestId().toString(),"attemptId",attemptId.toString(),"wireSha256",wire,
                "envelopeSha256",envelopeSha,"signatureSha256",signatureSha);
        syntheticCompletionHttp.register(new SyntheticCompletionController.Fixture(
                TEST_PROJECT_ID,work,envelope,receipt,attemptId,deliveryCommitment,query));
        try {
            assertEquals("READY",jdbcTemplate.queryForObject(
                    "SELECT state FROM record_work_items WHERE id=?",String.class,work));
            assertEquals(1,jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM protected_submission_attempts
                    WHERE work_item_id=? AND attempt_id=? AND wire_sha256=? AND instance_id=?
                    AND accepted_submission_id IS NULL
                    """,Integer.class,work,attemptId,wire,newInstance));
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,identity.sourceSubmissionId()));
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence WHERE work_item_id=?",Integer.class,work));
            assertEquals(original,jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?",
                    String.class,identity.sourceSubmissionId()));
            assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",withMobileAuthentication(authorization,() ->
                    explicitAcceptance.recoverExplicitCompletionV2(TEST_PROJECT_ID,work,envelope,receipt,attemptId)).state());
            var approval = mapper.createObjectNode();
            approval.put("state","READY_BOUND_NATIVE_FIXTURE");
            approval.put("project",TEST_PROJECT_ID.toString());
            approval.put("work",work.toString());
            approval.put("instanceId",newInstance);
            approval.put("revision",proposal.get("revision").asText());
            approval.put("xmlBytes",bytes);
            approval.put("xmlSha256",digest);
            approval.set("query",mapper.valueToTree(query));
            nativeBridgePublish(dir,"approval.json",approval.toString());
            System.out.println("U06_NATIVE_BACKEND_PHASE BOUND");
            // Grant lifetime is unchanged. The historical completion check may
            // finish after expiry, but the actual acceptance still uses live vetoes.
            while (!java.nio.file.Files.isRegularFile(dir.resolve("device.passed")) &&
                    System.nanoTime()<deadline) Thread.sleep(100);
            assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("device.passed")),"Native device recovery missing");
            System.out.println("U06_NATIVE_BACKEND_PHASE DEVICE_RECOVERED");
            assertTrue(syntheticCompletionHttp.acceptanceResponseWasDelayed(work));
            assertEquals("MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY",
                    withMobileAuthentication(authorization,() -> explicitAcceptance.recoverExplicitCompletionV2(
                            TEST_PROJECT_ID,work,envelope,receipt,attemptId)).state());
            assertEquals("COMPLETED",jdbcTemplate.queryForObject(
                    "SELECT state FROM record_work_items WHERE id=?",String.class,work));
            assertEquals(1,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,newInstance));
            String stored = jdbcTemplate.queryForObject(
                    "SELECT xml_content FROM submissions WHERE instance_id=? AND form_version_id=?",
                    String.class,newInstance,identity.targetFormVersionId());
            byte[] storedBytes = stored.getBytes(StandardCharsets.UTF_8);
            assertEquals(bytes,storedBytes.length);
            assertEquals(digest,nativeFixtureSha(storedBytes));
            assertTrue(stored.contains("<name>synthetic edited answer</name>"));
            assertFalse(stored.contains("NONDISCLOSABLE TEST ANSWER"));
            assertEquals(original,jdbcTemplate.queryForObject("SELECT xml_content FROM submissions WHERE id=?",
                    String.class,identity.sourceSubmissionId()));
            assertEquals(1,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,identity.sourceSubmissionId()));
            assertEquals(1,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
            assertEquals(1,jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence
                    WHERE work_item_id=? AND receipt_id=? AND attempt_id=? AND wire_sha256=?
                    """,Integer.class,work,receipt.receiptId(),attemptId,wire));
            assertEquals(1,jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM protected_submission_attempts WHERE work_item_id=?
                    AND attempt_id=? AND wire_sha256=? AND accepted_submission_id IS NOT NULL
                    """,Integer.class,work,attemptId,wire));
            System.out.println("U06_NATIVE_POSTGRES_EXACT_PACKAGE_COMPLETION_PASS");
        } finally { syntheticCompletionHttp.remove(work); }
    }

    private static String nativeFixtureSha(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void nativeBridgePublish(java.nio.file.Path dir,String name,String content) throws Exception {
        var pending = dir.resolve(name+".pending");
        java.nio.file.Files.writeString(pending,content,java.nio.file.StandardOpenOption.CREATE_NEW);
        java.nio.file.Files.move(pending,dir.resolve(name),java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private void exerciseExplicitConsumption(boolean mobileWins, boolean withdrawalWins,
                                             boolean keyRevocationWins, boolean committedQualification) throws Exception {
        var f = m3d4b2bFixture();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String base = m3d4b2b2bNativeUrl(f);
        var prior = mapper.readTree(m3d4bReviewerGet(base, f.signerToken()).body());
        UUID work = UUID.fromString(f.workId());
        var body = mapper.createObjectNode();
        body.put("workId", work.toString());
        body.put("sourceSubmissionId", jdbcTemplate.queryForObject(
                "SELECT source_submission_id FROM record_work_items WHERE id=?", UUID.class, work).toString());
        body.put("targetFormVersionId", jdbcTemplate.queryForObject(
                "SELECT target_form_version_id FROM record_work_items WHERE id=?", UUID.class, work).toString());
        body.put("sourceXFormSha256", prior.get("sourceXFormSha256").asText());
        body.put("targetXFormSha256", prior.get("targetXFormSha256").asText());
        var rule = body.putArray("rules").addObject();
        rule.put("sourcePath", "/data/name");
        rule.put("targetPath", "/data/name");
        rule.put("type", "TEXT");
        String url = base + "/explicit-inspection";
        var allowed = m3d4b2Post(url, f.signerToken(), body.toString());
        assertEquals(200, allowed.statusCode(), allowed.body());
        var proof = mapper.readTree(allowed.body());
        assertEquals("ADVISORY_EXPLICIT_NATIVE_SCHEMA_ONLY_NO_GRANT", proof.get("state").asText());
        assertTrue(proof.get("manifestSha256").asText().matches("[0-9a-f]{64}"));
        assertFalse(proof.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(proof.get("canTransfer").asBoolean());
        assertFalse(proof.get("canIssueGrant").asBoolean());
        assertFalse(allowed.body().contains("NONDISCLOSABLE TEST ANSWER"));
        var self = m3d4b2Post(url, f.reviewerToken(), body.toString());
        assertTrue(self.statusCode() == 404 || self.statusCode() == 409);
        var mobile = m3d4b2Post(url, authorization, body.toString());
        assertTrue(mobile.statusCode() == 401 || mobile.statusCode() == 403);
        var proposal = mapper.createObjectNode();
        proposal.put("recommendationEvidenceSha256", f.recommendationSha256());
        proposal.set("manifest", body.deepCopy());
        String proposalUrl = m3d4b2Endpoint(f.workId()) + "/" + f.recommendationId() + "/explicit-proposal";
        assertEquals(404, m3d4b2Post(proposalUrl, f.signerToken(), proposal.toString()).statusCode());
        var bound = m3d4b2Post(proposalUrl, f.reviewerToken(), proposal.toString());
        assertEquals(200, bound.statusCode(), bound.body());
        assertEquals(bound.body(), m3d4b2Post(proposalUrl, f.reviewerToken(), proposal.toString()).body());
        var confirmed = m3d4b2Post(url, f.signerToken(), body.toString());
        assertEquals(200, confirmed.statusCode(), confirmed.body());
        var confirmedProof = mapper.readTree(confirmed.body());
        assertEquals("REVIEWER_BOUND_NATIVE_SCHEMA_ONLY_NO_GRANT", confirmedProof.get("state").asText());
        var changed = proposal.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) changed.get("manifest").get("rules").get(0))
                .put("sourcePath", "/data/substitute");
        assertEquals(409, m3d4b2Post(proposalUrl, f.reviewerToken(), changed.toString()).statusCode());
        assertEquals(409, m3d4b2Post(url, f.signerToken(), changed.get("manifest").toString()).statusCode());
        // Endorsement only when the actual JavaRosa fixture proves native compatibility.
        var endorse = mapper.createObjectNode();
        endorse.set("manifest", body.deepCopy());
        endorse.put("recommendationEvidenceSha256", f.recommendationSha256());
        endorse.put("manifestSha256", confirmedProof.get("manifestSha256").asText());
        var receipt = m3d4b2Post(base + "/explicit-endorsement", f.signerToken(), endorse.toString());
        assertEquals("NATIVE_EXPLICIT_CANDIDATE_ONLY", confirmedProof.get("fields").get(0).get("state").asText(),
                confirmed.body());
        assertEquals(200, receipt.statusCode(), receipt.body());
        assertFalse(mapper.readTree(receipt.body()).get("canTransfer").asBoolean());
        assertEquals(receipt.body(), m3d4b2Post(base + "/explicit-endorsement",
                f.signerToken(), endorse.toString()).body());

        String consentUrl = base + "/consent-evidence";
        var scope = mapper.createObjectNode();
        scope.set("manifest", body.deepCopy());
        scope.put("endorsementSha256", mapper.readTree(receipt.body()).get("evidenceSha256").asText());
        var attestation = mapper.createObjectNode();
        attestation.set("scope", scope);
        attestation.put("externalEvidenceSha256", "e".repeat(64));
        long expiry = java.time.Instant.now().getEpochSecond() + 3600;
        attestation.put("expiresEpochSecond", expiry);
        assertEquals("MISSING_EXTERNAL_CONSENT_EVIDENCE", mapper.readTree(
                m3d4b2Post(consentUrl + "/inspect", f.signerToken(), scope.toString()).body()).get("state").asText());
        var mobileConsent = m3d4b2Post(consentUrl, authorization, attestation.toString());
        assertTrue(mobileConsent.statusCode() == 401 || mobileConsent.statusCode() == 403);
        attestation.put("expiresEpochSecond", expiry + 86400);
        assertEquals(400, m3d4b2Post(consentUrl, f.signerToken(), attestation.toString()).statusCode());
        attestation.put("expiresEpochSecond", expiry);
        var consent = m3d4b2Post(consentUrl, f.signerToken(), attestation.toString());
        assertEquals(200, consent.statusCode(), consent.body());
        var consentEvidence = mapper.readTree(consent.body());
        assertFalse(consentEvidence.get("canTransfer").asBoolean());
        assertFalse(consentEvidence.get("canIssueGrant").asBoolean());
        assertEquals(consent.body(), m3d4b2Post(consentUrl, f.signerToken(), attestation.toString()).body());
        attestation.put("externalEvidenceSha256", "f".repeat(64));
        assertEquals(409, m3d4b2Post(consentUrl, f.signerToken(), attestation.toString()).statusCode());
        attestation.put("externalEvidenceSha256", "e".repeat(64));
        var status = m3d4b2Post(consentUrl + "/inspect", f.signerToken(), scope.toString());
        assertEquals(200, status.statusCode(), status.body());
        assertEquals("EXTERNAL_CONSENT_ATTESTATION_ONLY_NO_GRANT", mapper.readTree(status.body()).get("state").asText());
        UUID rec = UUID.fromString(f.recommendationId());
        var authorizationScope = mapper.treeToValue(scope,
                org.odk.platform.service.ExplicitMappingConsentEvidenceService.Scope.class);
        // A Bearer header alone is insufficient without authentication.
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN,
                assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                        explicitAuthorizationContext.inspect(TEST_PROJECT_ID, work, rec,
                                f.signerToken(), authorizationScope)).getStatusCode());
        var candidate = inspectExplicitAuthorizationAsWebUser(TEST_PROJECT_ID, work, rec,
                f.signerToken(), authorizationScope);
        UUID actor = jdbcTemplate.queryForObject(
                "SELECT assigned_app_user_id FROM record_work_items WHERE id=?", UUID.class, work);
        assertEquals(actor, candidate.intendedActorId());
        assertEquals(f.recommendationSha256(), candidate.recommendationSha256());
        assertEquals(consentEvidence.get("evidenceSha256").asText(), candidate.consentEvidenceSha256());
        assertEquals(expiry, candidate.consentExpiresAt().getEpochSecond());
        assertFalse(candidate.canReadHistoricalAnswers());
        assertFalse(candidate.canIssueGrant());
        assertFalse(candidate.canTransfer());
        assertFalse(candidate.canFinalize());
        assertFalse(candidate.canSubmit());
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                inspectExplicitAuthorizationAsWebUser(TEST_PROJECT_ID, work, rec,
                        f.reviewerToken(), authorizationScope));
        try {
            jdbcTemplate.update("UPDATE submissions SET submitted_by_id=NULL WHERE id=?",
                    candidate.sourceSubmissionId());
            assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                    inspectExplicitAuthorizationAsWebUser(TEST_PROJECT_ID, work, rec,
                            f.signerToken(), authorizationScope));
        } finally {
            jdbcTemplate.update("UPDATE submissions SET submitted_by_id=? WHERE id=?",
                    actor, candidate.sourceSubmissionId());
        }
        try {
            jdbcTemplate.update("UPDATE app_users SET is_active=FALSE WHERE id=?", actor);
            assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                    inspectExplicitAuthorizationAsWebUser(TEST_PROJECT_ID, work, rec,
                            f.signerToken(), authorizationScope));
        } finally {
            jdbcTemplate.update("UPDATE app_users SET is_active=TRUE WHERE id=?", actor);
        }
        assertEquals(actor, inspectExplicitAuthorizationAsWebUser(TEST_PROJECT_ID, work, rec,
                f.signerToken(), authorizationScope).intendedActorId());

        // Synthetic independent verifier, never a production consent authority.
        var consentNow = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var verifiedExpiry = candidate.consentExpiresAt();
        String independentDigest = "7".repeat(64);
        org.odk.platform.service.ExplicitMappingConsentVerification.Verifier syntheticVerifier =
                expected -> java.util.Optional.of(new org.odk.platform.service.ExplicitMappingConsentVerification.Finding(
                        expected, org.odk.platform.service.ExplicitMappingConsentVerification.Disposition.VERIFIED,
                        "8".repeat(64), independentDigest, consentNow.minusSeconds(1), verifiedExpiry));
        java.util.function.Supplier<Boolean> currentConsent = () -> verifiedConsent.hasCurrentEvidence(
                TEST_PROJECT_ID, work, rec, f.signerToken(), authorizationScope);
        java.util.function.Function<org.odk.platform.service.ExplicitMappingConsentVerification.Verifier, Boolean>
                persistConsent = verifier -> {
                    try {
                        verifiedConsent.register(TEST_PROJECT_ID, work, rec, f.signerToken(),
                                authorizationScope, "synthetic-test-only", verifier);
                        return Boolean.TRUE;
                    } catch (RuntimeException ex) {
                        throw ex;
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                };
        assertFalse(withWebAuthentication(f.signerToken(), currentConsent));
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                () -> persistConsent.apply(expected -> java.util.Optional.empty())));
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                () -> persistConsent.apply(expected -> { throw new java.io.IOException("Synthetic outage"); })));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_verified_consent WHERE recommendation_id=?", Integer.class, rec));
        var consentRollback = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        withWebAuthentication(f.signerToken(), () -> consentRollback.execute(tx -> {
            assertTrue(persistConsent.apply(syntheticVerifier));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_verified_consent WHERE recommendation_id=?", Integer.class, rec));
            tx.setRollbackOnly();
            return Boolean.TRUE;
        }));
        assertFalse(withWebAuthentication(f.signerToken(), currentConsent));
        assertTrue(withWebAuthentication(f.signerToken(), () -> persistConsent.apply(syntheticVerifier)));
        assertTrue(withWebAuthentication(f.signerToken(), currentConsent));
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                () -> persistConsent.apply(syntheticVerifier)));
        // Synthetic signing only: never enroll a production key or expose
        // an issuance endpoint. The explicit registry must be separate.
        var clock = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var keyId = "explicit-synthetic-" + UUID.randomUUID();
        var keyPair = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        jdbcTemplate.update("""
                INSERT INTO typed_mapping_trust_keys
                (key_id, project_id, public_key_spki, valid_from, valid_until, registered_by)
                VALUES (?, ?, ?, ?, ?, ?)
                """, keyId, TEST_PROJECT_ID, keyPair.getPublic().getEncoded(),
                java.sql.Timestamp.from(clock.minusSeconds(60)),
                java.sql.Timestamp.from(clock.plusSeconds(3600)), candidate.independentSignerId());
        org.odk.platform.service.ExplicitMappingEvidenceSigner.Custody custody = (p, k, bytes) -> {
            assertEquals(TEST_PROJECT_ID, p);
            assertEquals(keyId, k);
            var signing = java.security.Signature.getInstance("Ed25519");
            signing.initSign(keyPair.getPrivate());
            signing.update(bytes);
            return signing.sign();
        };
        assertThrows(java.io.UncheckedIOException.class, () ->
                withWebAuthentication(f.signerToken(), () -> {
                    try {
                        return explicitRegistration.register(TEST_PROJECT_ID, work, rec, f.signerToken(),
                                authorizationScope, keyId, java.time.Duration.ofSeconds(60),
                                (p, k, b) -> { throw new java.security.GeneralSecurityException("Synthetic failure"); });
                    } catch (java.security.GeneralSecurityException ex) {
                        throw new java.io.UncheckedIOException(new java.io.IOException(ex));
                    }
                }));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_explicit_grant_registry WHERE recommendation_id=?",
                Integer.class, rec));
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingAuthorizationEnvelope.Envelope>
                register = () -> {
                    try {
                        return explicitRegistration.register(TEST_PROJECT_ID, work, rec, f.signerToken(),
                                authorizationScope, keyId, java.time.Duration.ofSeconds(120), custody);
                    } catch (java.security.GeneralSecurityException ex) {
                        throw new IllegalStateException(ex);
                    }
                };
        // Force an outer transaction rollback after a real successful INSERT.
        var rollback = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        withWebAuthentication(f.signerToken(), () -> rollback.execute(tx -> {
            var transientEnvelope = register.get();
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_explicit_grant_registry WHERE grant_id=?",
                    Integer.class, transientEnvelope.scope().identity().grantId()));
            tx.setRollbackOnly();
            return Boolean.TRUE;
        }));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_explicit_grant_registry WHERE recommendation_id=?",
                Integer.class, rec));

        // Two authenticated callers race for the same READY work item.
        // Hold the winner inside custody while the second caller enters.
        var enteredCustody = new java.util.concurrent.CountDownLatch(1);
        var secondStarted = new java.util.concurrent.CountDownLatch(1);
        var releaseCustody = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        org.odk.platform.service.ExplicitMappingAuthorizationEnvelope.Envelope envelope;
        try {
            var first = pool.submit(() -> withWebAuthentication(f.signerToken(), () -> {
                try {
                    return explicitRegistration.register(TEST_PROJECT_ID, work, rec, f.signerToken(),
                            authorizationScope, keyId, java.time.Duration.ofSeconds(120), (p, k, b) -> {
                                enteredCustody.countDown();
                                try {
                                    if (!releaseCustody.await(10, java.util.concurrent.TimeUnit.SECONDS))
                                        throw new java.security.GeneralSecurityException("Test custody timeout");
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                    throw new java.security.GeneralSecurityException(ex);
                                }
                                return custody.sign(p, k, b);
                            });
                } catch (java.security.GeneralSecurityException ex) {
                    throw new IllegalStateException(ex);
                }
            }));
            assertTrue(enteredCustody.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var second = pool.submit(() -> withWebAuthentication(f.signerToken(), () -> {
                secondStarted.countDown();
                assertThrows(IllegalStateException.class, register::get);
                return Boolean.TRUE;
            }));
            assertTrue(secondStarted.await(10, java.util.concurrent.TimeUnit.SECONDS));
            releaseCustody.countDown();
            envelope = first.get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(second.get(30, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            releaseCustody.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS));
        }
        // Exercise V2 registration in the same authenticated real-database fixture.
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.Envelope>
                registerV2 = () -> {
                    try {
                        return v2Registration.register(TEST_PROJECT_ID, work, rec, f.signerToken(),
                                authorizationScope, keyId, java.time.Duration.ofSeconds(120), custody);
                    } catch (java.security.GeneralSecurityException ex) {
                        throw new IllegalStateException(ex);
                    }
                };
        withWebAuthentication(f.signerToken(), () -> rollback.execute(tx -> {
            var transientV2 = registerV2.get();
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_consent_bound_registry WHERE grant_id=?",
                    Integer.class, transientV2.scope().mapping().identity().grantId()));
            tx.setRollbackOnly();
            return Boolean.TRUE;
        }));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_consent_bound_registry WHERE recommendation_id=?",
                Integer.class, rec));
        var v2Envelope = withWebAuthentication(f.signerToken(), registerV2);
        assertEquals(independentDigest, v2Envelope.scope().consent().verificationEvidenceSha256());
        assertEquals("synthetic-test-only", v2Envelope.scope().consent().verifierReference());
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(), registerV2));
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence>
                inspectV2 = () -> mobileSignature.inspectV2(TEST_PROJECT_ID, work, v2Envelope);
        var v2Proof = withMobileAuthentication(authorization, inspectV2);
        assertEquals("MOBILE_REGISTERED_V2_EVIDENCE_ONLY_NO_AUTHORITY", v2Proof.state());
        assertFalse(v2Proof.canConsume());
        assertFalse(v2Proof.canReadHistoricalAnswers());
        assertFalse(v2Proof.canTransfer());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withWebAuthentication(f.signerToken(), inspectV2));
        UUID v2Request = UUID.randomUUID();
        if (keyRevocationWins) {
            String database = jdbcTemplate.execute(
                    (org.springframework.jdbc.core.ConnectionCallback<String>) connection ->
                            connection.getMetaData().getDatabaseProductName());
            var revocationInserted = new java.util.concurrent.CountDownLatch(1);
            var consumerEntered = new java.util.concurrent.CountDownLatch(1);
            var releaseRevocation = new java.util.concurrent.CountDownLatch(1);
            var revocationPool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                var revoker = revocationPool.submit(() -> rollback.execute(tx -> {
                    // PostgreSQL must acquire the key lock through V20 itself.
                    // H2 has no PL/pgSQL trigger; simulate the same lock protocol.
                    if (!"PostgreSQL".equals(database)) {
                        assertEquals(keyId, jdbcTemplate.queryForObject(
                                "SELECT key_id FROM typed_mapping_trust_keys WHERE key_id=? FOR UPDATE",
                                String.class, keyId));
                    }
                    assertEquals(1, jdbcTemplate.update("""
                            INSERT INTO typed_mapping_key_revocations (key_id, revoked_by, reason)
                            VALUES (?, ?, 'SECURITY')
                            """, keyId, candidate.independentSignerId()));
                    revocationInserted.countDown();
                    try {
                        assertTrue(releaseRevocation.await(10, java.util.concurrent.TimeUnit.SECONDS));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    return Boolean.TRUE;
                }));
                assertTrue(revocationInserted.await(15, java.util.concurrent.TimeUnit.SECONDS));
                var consumer = revocationPool.submit(() -> withMobileAuthentication(authorization, () -> {
                    consumerEntered.countDown();
                    assertThrows(IllegalStateException.class,
                            () -> v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, v2Request));
                    return Boolean.TRUE;
                }));
                assertTrue(consumerEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
                releaseRevocation.countDown();
                assertTrue(revoker.get(30, java.util.concurrent.TimeUnit.SECONDS));
                assertTrue(consumer.get(30, java.util.concurrent.TimeUnit.SECONDS));
            } finally {
                releaseRevocation.countDown();
                revocationPool.shutdownNow();
                assertTrue(revocationPool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_key_revocations WHERE key_id=?", Integer.class, keyId));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_consent_bound_consumptions WHERE recommendation_id=?",
                    Integer.class, rec));
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectV2).state());
            return;
        }
        if (withdrawalWins) {
            var withdrawalInserted = new java.util.concurrent.CountDownLatch(1);
            var consumerEntered = new java.util.concurrent.CountDownLatch(1);
            var releaseWithdrawal = new java.util.concurrent.CountDownLatch(1);
            var withdrawalPool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                var withdrawalWinner = withdrawalPool.submit(() -> withWebAuthentication(f.signerToken(),
                        () -> rollback.execute(tx -> {
                            var veto = verifiedConsent.withdraw(TEST_PROJECT_ID, work, rec,
                                    f.signerToken(), independentDigest,
                                    org.odk.platform.service.ExplicitMappingVerifiedConsentLedger.WithdrawalReason.SECURITY);
                            withdrawalInserted.countDown();
                            try {
                                assertTrue(releaseWithdrawal.await(10, java.util.concurrent.TimeUnit.SECONDS));
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException(ex);
                            }
                            return veto;
                        })));
                assertTrue(withdrawalInserted.await(15, java.util.concurrent.TimeUnit.SECONDS));
                var waitingConsumer = withdrawalPool.submit(() -> withMobileAuthentication(authorization, () -> {
                    consumerEntered.countDown();
                    assertThrows(IllegalStateException.class,
                            () -> v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, v2Request));
                    return Boolean.TRUE;
                }));
                assertTrue(consumerEntered.await(10, java.util.concurrent.TimeUnit.SECONDS));
                releaseWithdrawal.countDown();
                assertFalse(withdrawalWinner.get(30, java.util.concurrent.TimeUnit.SECONDS).canTransfer());
                assertTrue(waitingConsumer.get(30, java.util.concurrent.TimeUnit.SECONDS));
            } finally {
                releaseWithdrawal.countDown();
                withdrawalPool.shutdownNow();
                assertTrue(withdrawalPool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_verified_consent_withdrawals WHERE recommendation_id=?",
                    Integer.class, rec));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_consent_bound_consumptions WHERE recommendation_id=?",
                    Integer.class, rec));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_explicit_consumptions WHERE recommendation_id=?",
                    Integer.class, rec));
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectV2).state());
            return;
        }
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withWebAuthentication(f.signerToken(),
                        () -> v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, v2Request)));
        withMobileAuthentication(authorization, () -> rollback.execute(tx -> {
            var v2Receipt = v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, v2Request);
            assertEquals(v2Envelope.scope().mapping().identity().grantId(), v2Receipt.grantId());
            assertEquals(rec, v2Receipt.recommendationId());
            assertFalse(v2Receipt.canReadHistoricalAnswers());
            assertFalse(v2Receipt.canTransfer());
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_consent_bound_consumptions WHERE recommendation_id=?",
                    Integer.class, rec));
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", inspectV2.get().state());
            tx.setRollbackOnly();
            return Boolean.TRUE;
        }));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_consent_bound_consumptions WHERE recommendation_id=?",
                Integer.class, rec));
        assertEquals("MOBILE_REGISTERED_V2_EVIDENCE_ONLY_NO_AUTHORITY",
                withMobileAuthentication(authorization, inspectV2).state());
        var v1Substitution = new org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.Envelope(
                v2Envelope.scope(), envelope.signatureBase64Url());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization,
                () -> mobileSignature.inspectV2(TEST_PROJECT_ID, work, v1Substitution)).state());

        var identity = envelope.scope().identity();
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileScopeService.Evidence>
                inspectMobile = () -> mobileScope.inspect(TEST_PROJECT_ID, work, envelope.scope());
        var mobileEvidence = withMobileAuthentication(authorization, inspectMobile);
        assertEquals(actor, mobileEvidence.actorId());
        assertFalse(mobileEvidence.canReadHistoricalAnswers());
        assertFalse(mobileEvidence.canTransfer());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withWebAuthentication(f.signerToken(), inspectMobile));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withMobileAuthentication("Basic " + Base64.getEncoder().encodeToString(
                        "m2_synthetic_appuser:incorrect-test-password".getBytes(StandardCharsets.UTF_8)), inspectMobile));
        ensureAppUser("u06_scope_other", "synthetic-scope-only");
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withMobileAuthentication("Basic " + Base64.getEncoder().encodeToString(
                        "u06_scope_other:synthetic-scope-only".getBytes(StandardCharsets.UTF_8)), inspectMobile));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withMobileAuthentication(authorization,
                        () -> mobileScope.inspect(UUID.randomUUID(), work, envelope.scope())));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withMobileAuthentication(authorization,
                        () -> mobileScope.inspect(TEST_PROJECT_ID, UUID.randomUUID(), envelope.scope())));
        UUID mobileFormId = jdbcTemplate.queryForObject("SELECT form_id FROM submissions WHERE id=?",
                UUID.class, identity.sourceSubmissionId());
        var activeAssignments = jdbcTemplate.query("""
                SELECT id FROM app_user_projects WHERE app_user_id=? AND project_id=?
                  AND status='ACTIVE' AND (form_id IS NULL OR form_id=?)
                """, (rs, n) -> rs.getObject(1, UUID.class), actor, TEST_PROJECT_ID, mobileFormId);
        assertFalse(activeAssignments.isEmpty());
        try {
            for (UUID assignmentId : activeAssignments)
                jdbcTemplate.update("UPDATE app_user_projects SET status='INACTIVE' WHERE id=?", assignmentId);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> withMobileAuthentication(authorization, inspectMobile));
        } finally {
            for (UUID assignmentId : activeAssignments)
                jdbcTemplate.update("UPDATE app_user_projects SET status='ACTIVE' WHERE id=?", assignmentId);
        }
        try {
            jdbcTemplate.update("UPDATE app_users SET is_verified=FALSE WHERE id=?", actor);
            assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> withMobileAuthentication(authorization, inspectMobile));
        } finally {
            jdbcTemplate.update("UPDATE app_users SET is_verified=TRUE WHERE id=?", actor);
        }
        assertEquals(actor, withMobileAuthentication(authorization, inspectMobile).actorId());

        byte[] signature = Base64.getUrlDecoder().decode(envelope.signatureBase64Url());
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence>
                inspectMobileSignature = () -> mobileSignature.inspect(TEST_PROJECT_ID, work, envelope);
        var mobileSignatureProof = withMobileAuthentication(authorization, inspectMobileSignature);
        assertEquals("MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY", mobileSignatureProof.state());
        assertEquals(identity.grantId(), mobileSignatureProof.grantId());
        assertFalse(mobileSignatureProof.canConsume());
        assertFalse(mobileSignatureProof.canReadHistoricalAnswers());
        assertFalse(mobileSignatureProof.canTransfer());
        assertFalse(mobileSignatureProof.canSubmit());
        // Recorded reviewers must retain their live project authority.
        for (UUID recordedReviewer : List.of(identity.originalReviewerId(), identity.finalSignerId())) {
            var membershipIds = jdbcTemplate.query("""
                    SELECT id FROM project_members WHERE project_id=? AND user_id=? AND is_active=TRUE
                    """, (rs, n) -> rs.getObject(1, UUID.class), TEST_PROJECT_ID, recordedReviewer);
            assertFalse(membershipIds.isEmpty());
            try {
                for (UUID memberId : membershipIds)
                    jdbcTemplate.update("UPDATE project_members SET is_active=FALSE WHERE id=?", memberId);
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                        withMobileAuthentication(authorization, inspectMobileSignature).state());
            } finally {
                for (UUID memberId : membershipIds)
                    jdbcTemplate.update("UPDATE project_members SET is_active=TRUE WHERE id=?", memberId);
            }
            assertEquals("MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        }
        // A changed normalized field disposition must fail independently of
        // the unchanged recommendation header and canonical proposal.
        String originalFieldDisposition = jdbcTemplate.queryForObject(
                "SELECT disposition FROM typed_mapping_review_fields WHERE recommendation_id=? AND target_path=?",
                String.class, rec, "/data/name");
        assertEquals("ESCALATE_FOR_RULE_REVIEW", originalFieldDisposition);
        try {
            jdbcTemplate.update("DELETE FROM typed_mapping_review_fields WHERE recommendation_id=? AND target_path=?",
                    rec, "/data/name");
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        } finally {
            jdbcTemplate.update("""
                    INSERT INTO typed_mapping_review_fields (recommendation_id, target_path, disposition)
                    VALUES (?,?,?)
                    """, rec, "/data/name", originalFieldDisposition);
        }
        assertEquals("MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",
                withMobileAuthentication(authorization, inspectMobileSignature).state());

        String canonicalProposalBeforeDrift = jdbcTemplate.queryForObject(
                "SELECT manifest_canonical FROM typed_mapping_explicit_proposals WHERE recommendation_id=?",
                String.class, rec);
        try {
            jdbcTemplate.update("UPDATE typed_mapping_explicit_proposals SET manifest_canonical=? WHERE recommendation_id=?",
                    canonicalProposalBeforeDrift + " ", rec);
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        } finally {
            jdbcTemplate.update("UPDATE typed_mapping_explicit_proposals SET manifest_canonical=? WHERE recommendation_id=?",
                    canonicalProposalBeforeDrift, rec);
        }
        String recordedRequestBeforeDrift = jdbcTemplate.queryForObject(
                "SELECT client_request_id FROM typed_mapping_review_recommendations WHERE id=?", String.class, rec);
        try {
            jdbcTemplate.update("UPDATE typed_mapping_review_recommendations SET client_request_id=? WHERE id=?",
                    "synthetic-drift-" + UUID.randomUUID(), rec);
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        } finally {
            jdbcTemplate.update("UPDATE typed_mapping_review_recommendations SET client_request_id=? WHERE id=?",
                    recordedRequestBeforeDrift, rec);
        }
        assertEquals("MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",
                withMobileAuthentication(authorization, inspectMobileSignature).state());

        // Change live XML without changing its registered fingerprint.
        UUID historicVersionForDrift = jdbcTemplate.queryForObject(
                "SELECT source_form_version_id FROM record_work_items WHERE id=?", UUID.class, work);
        for (var drift : java.util.List.of(
                java.util.Map.entry("submissions", identity.sourceSubmissionId()),
                java.util.Map.entry("form_versions", historicVersionForDrift),
                java.util.Map.entry("form_versions", identity.targetFormVersionId()))) {
            String originalXmlForDrift = jdbcTemplate.queryForObject(
                    "SELECT xml_content FROM " + drift.getKey() + " WHERE id=?", String.class, drift.getValue());
            assertNotNull(originalXmlForDrift);
            try {
                jdbcTemplate.update("UPDATE " + drift.getKey() + " SET xml_content=? WHERE id=?",
                        originalXmlForDrift + "\n<!-- synthetic drift -->", drift.getValue());
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                        withMobileAuthentication(authorization, inspectMobileSignature).state());
            } finally {
                jdbcTemplate.update("UPDATE " + drift.getKey() + " SET xml_content=? WHERE id=?",
                        originalXmlForDrift, drift.getValue());
            }
            assertEquals("MOBILE_REGISTERED_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        }

        byte[] alteredMobileSignature = signature.clone();
        alteredMobileSignature[0] ^= 1;
        var alteredMobileEnvelope = new org.odk.platform.service.ExplicitMappingAuthorizationEnvelope.Envelope(
                envelope.scope(), Base64.getUrlEncoder().withoutPadding().encodeToString(alteredMobileSignature));
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization,
                () -> mobileSignature.inspect(TEST_PROJECT_ID, work, alteredMobileEnvelope)).state());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withWebAuthentication(f.signerToken(), inspectMobileSignature));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> withMobileAuthentication("Basic " + Base64.getEncoder().encodeToString(
                        "u06_scope_other:synthetic-scope-only".getBytes(StandardCharsets.UTF_8)), inspectMobileSignature));

        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(), register));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_explicit_grant_registry WHERE recommendation_id=?",
                Integer.class, rec));
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingAuthorizationEnvelope.Evidence>
                verifyExplicit = () -> explicitAuthorizationRegistry.inspect(TEST_PROJECT_ID, work, rec,
                        f.signerToken(), authorizationScope, envelope);
        var verified = withWebAuthentication(f.signerToken(), verifyExplicit);
        assertEquals("VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT", verified.state());
        assertFalse(verified.canReadHistoricalAnswers());
        assertFalse(verified.canIssueGrant());
        assertFalse(verified.canTransfer());
        assertFalse(verified.canFinalize());
        assertFalse(verified.canSubmit());
        assertEquals("BLOCKED_EXPLICIT_CONTEXT_OR_REGISTRY_UNAVAILABLE",
                verifyExplicit.get().state());
        try {
            jdbcTemplate.update("UPDATE typed_mapping_explicit_grant_registry SET signature_sha256=? WHERE grant_id=?",
                    "0".repeat(64), identity.grantId());
            assertEquals("BLOCKED_EXPLICIT_REGISTRY_DRIFT",
                    withWebAuthentication(f.signerToken(), verifyExplicit).state());
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        } finally {
            jdbcTemplate.update("UPDATE typed_mapping_explicit_grant_registry SET signature_sha256=? WHERE grant_id=?",
                    m3d4c2aHex(signature), identity.grantId());
        }
        jdbcTemplate.update("""
                INSERT INTO typed_mapping_key_revocations (key_id, revoked_by, reason)
                VALUES (?, ?, 'SECURITY')
                """, keyId, candidate.independentSignerId());
        assertEquals("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED",
                withWebAuthentication(f.signerToken(), verifyExplicit).state());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                withMobileAuthentication(authorization, inspectMobileSignature).state());
        jdbcTemplate.update("DELETE FROM typed_mapping_key_revocations WHERE key_id=?", keyId);
        jdbcTemplate.update("""
                INSERT INTO typed_mapping_explicit_grant_revocations (grant_id, revoked_by, reason)
                VALUES (?, ?, 'SECURITY')
                """, identity.grantId(), candidate.independentSignerId());
        assertEquals("BLOCKED_REVOKED_WITHDRAWN_OR_DENIED",
                withWebAuthentication(f.signerToken(), verifyExplicit).state());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                withMobileAuthentication(authorization, inspectMobileSignature).state());
        jdbcTemplate.update("DELETE FROM typed_mapping_explicit_grant_revocations WHERE grant_id=?", identity.grantId());
        assertEquals("VERIFIED_EXPLICIT_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT",
                withWebAuthentication(f.signerToken(), verifyExplicit).state());
        try {
            jdbcTemplate.update("UPDATE typed_mapping_consent_evidence SET external_evidence_sha256=? WHERE recommendation_id=?",
                    "0".repeat(64), rec);
            assertEquals(409, m3d4b2Post(consentUrl + "/inspect", f.signerToken(), scope.toString()).statusCode());
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, inspectMobileSignature).state());
        } finally {
            jdbcTemplate.update("UPDATE typed_mapping_consent_evidence SET external_evidence_sha256=? WHERE recommendation_id=?",
                    "e".repeat(64), rec);
        }
        // Rehearse consumption under the existing authenticated web policy.
        // This is not a mobile authorization or historical-answer delivery test.
        UUID consumptionRequest = UUID.randomUUID();
        java.util.function.Function<UUID, org.odk.platform.service.ExplicitMappingConsumptionService.Receipt>
                consume = requestId -> {
                    try {
                        return explicitConsumption.recordEvidenceConsumption(TEST_PROJECT_ID, work, rec,
                                f.signerToken(), authorizationScope, envelope, requestId);
                    } catch (RuntimeException ex) {
                        throw ex;
                    } catch (Exception ex) {
                        throw new IllegalStateException(ex);
                    }
                };
        var consumptionRollback = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        withWebAuthentication(f.signerToken(), () -> consumptionRollback.execute(tx -> {
            var consumptionReceipt = consume.apply(consumptionRequest);
            assertFalse(consumptionReceipt.canReadHistoricalAnswers());
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_explicit_consumptions WHERE receipt_id=?",
                    Integer.class, consumptionReceipt.receiptId()));
            tx.setRollbackOnly();
            return Boolean.TRUE;
        }));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_explicit_consumptions WHERE recommendation_id=?",
                Integer.class, rec));

        // Withdrawal within a transaction must block consumption even before commit.
        withWebAuthentication(f.signerToken(), () -> consumptionRollback.execute(tx -> {
            verifiedConsent.withdraw(TEST_PROJECT_ID, work, rec, f.signerToken(), independentDigest,
                    org.odk.platform.service.ExplicitMappingVerifiedConsentLedger.WithdrawalReason.SECURITY);
            assertThrows(IllegalStateException.class, () -> consume.apply(consumptionRequest));
            tx.setRollbackOnly();
            return Boolean.TRUE;
        }));
        assertTrue(withWebAuthentication(f.signerToken(), currentConsent));
        // Revoked key must prevent the first consumption, not merely a replay.
        jdbcTemplate.update("""
                INSERT INTO typed_mapping_key_revocations (key_id, revoked_by, reason)
                VALUES (?, ?, 'SECURITY')
                """, keyId, candidate.independentSignerId());
        try {
            assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                    () -> consume.apply(consumptionRequest)));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_explicit_consumptions WHERE recommendation_id=?",
                    Integer.class, rec));
        } finally {
            jdbcTemplate.update("DELETE FROM typed_mapping_key_revocations WHERE key_id=?", keyId);
        }

        // V2 receipt creation must wait for the same project mutation lock
        // used by restricted delivery, not just the READY work/key locks.
        // Roll back the probe so the original cross-protocol race remains intact.
        var receiptProbeStarted = new java.util.concurrent.CountDownLatch(1);
        var receiptProbeFinished = new java.util.concurrent.CountDownLatch(1);
        var receiptProbePool = java.util.concurrent.Executors.newSingleThreadExecutor();
        UUID receiptProbeRequest = UUID.randomUUID();
        try {
            var probe = consumptionRollback.execute(tx -> {
                assertEquals(TEST_PROJECT_ID, jdbcTemplate.queryForObject(
                        "SELECT id FROM projects WHERE id=? FOR UPDATE", UUID.class, TEST_PROJECT_ID));
                var pending = receiptProbePool.submit(() -> {
                    receiptProbeStarted.countDown();
                    try {
                        return withMobileAuthentication(authorization, () -> consumptionRollback.execute(inner -> {
                            var probeReceipt = v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, receiptProbeRequest);
                            inner.setRollbackOnly();
                            return probeReceipt;
                        }));
                    } finally {
                        receiptProbeFinished.countDown();
                    }
                });
                try {
                    assertTrue(receiptProbeStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
                    assertFalse(receiptProbeFinished.await(250, java.util.concurrent.TimeUnit.MILLISECONDS),
                            "V2 receipt creation must wait for the project mutation lock");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return pending;
            });
            assertEquals(receiptProbeRequest, probe.get(30, java.util.concurrent.TimeUnit.SECONDS).requestId());
        } finally {
            receiptProbePool.shutdownNow();
            assertTrue(receiptProbePool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_consumption_claims WHERE request_id=?",
                Integer.class, receiptProbeRequest));

        // Rolled-back receipt claims must never be recoverable as committed.
        assertTrue(withMobileAuthentication(authorization, () ->
                mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope,
                        receiptProbeRequest)).isEmpty());

        // Keep the first INSERT uncommitted while a competing authenticated
        // request enters the service. The READY work lock serializes them.
        var consumptionInserted = new java.util.concurrent.CountDownLatch(1);
        var competingConsumptionStarted = new java.util.concurrent.CountDownLatch(1);
        var releaseConsumption = new java.util.concurrent.CountDownLatch(1);
        var consumptionPool = java.util.concurrent.Executors.newFixedThreadPool(2);
        org.odk.platform.service.ExplicitMappingConsumptionService.Receipt consumptionReceipt;
        try {
            java.util.function.Supplier<org.odk.platform.service.ExplicitMappingConsumptionService.Receipt>
                    win = () -> consumptionRollback.execute(tx -> {
                        var firstConsumption = mobileWins ?
                                v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, v2Request) :
                                consume.apply(consumptionRequest);
                        consumptionInserted.countDown();
                        try {
                            assertTrue(releaseConsumption.await(10, java.util.concurrent.TimeUnit.SECONDS));
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(ex);
                        }
                        return firstConsumption;
                    });
            var winner = consumptionPool.submit(() -> mobileWins ?
                    withMobileAuthentication(authorization, win) :
                    withWebAuthentication(f.signerToken(), win));
            assertTrue(consumptionInserted.await(15, java.util.concurrent.TimeUnit.SECONDS));
            java.util.function.Supplier<Boolean> compete = () -> {
                competingConsumptionStarted.countDown();
                if (mobileWins) {
                    assertThrows(IllegalStateException.class, () -> consume.apply(UUID.randomUUID()));
                } else {
                    assertThrows(IllegalStateException.class, () ->
                            v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, UUID.randomUUID()));
                }
                return Boolean.TRUE;
            };
            var competitor = consumptionPool.submit(() -> mobileWins ?
                    withWebAuthentication(f.signerToken(), compete) :
                    withMobileAuthentication(authorization, compete));
            assertTrue(competingConsumptionStarted.await(10, java.util.concurrent.TimeUnit.SECONDS));
            releaseConsumption.countDown();
            consumptionReceipt = winner.get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(competitor.get(30, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            releaseConsumption.countDown();
            consumptionPool.shutdownNow();
            assertTrue(consumptionPool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals(mobileWins ? v2Envelope.scope().mapping().identity().grantId() : identity.grantId(),
                consumptionReceipt.grantId());
        assertEquals(rec, consumptionReceipt.recommendationId());
        assertEquals(mobileWins ? v2Request : consumptionRequest, consumptionReceipt.requestId());
        assertEquals(mobileWins ? "V2" : "V1", jdbcTemplate.queryForObject(
                "SELECT protocol FROM typed_mapping_consumption_claims WHERE request_id=? AND recommendation_id=? AND grant_id=? AND receipt_id=?",
                String.class, consumptionReceipt.requestId(), rec, consumptionReceipt.grantId(), consumptionReceipt.receiptId()));
        // Independently test global request uniqueness, not just the same-work lock:
        // all other identifiers are deliberately distinct from the winner.
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbcTemplate.update("""
                        INSERT INTO typed_mapping_consumption_claims
                        (request_id, recommendation_id, grant_id, receipt_id, protocol)
                        VALUES (?,?,?,?,?)
                        """, consumptionReceipt.requestId(), UUID.randomUUID(), UUID.randomUUID(),
                        UUID.randomUUID(), mobileWins ? "V1" : "V2"));

        assertThrows(IllegalStateException.class, () -> withMobileAuthentication(authorization,
                () -> v2Consumption.record(TEST_PROJECT_ID, work, v2Envelope, v2Request)));
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                withMobileAuthentication(authorization, inspectV2).state());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                withMobileAuthentication(authorization, inspectMobileSignature).state());
        assertFalse(consumptionReceipt.canTransfer());
        assertFalse(consumptionReceipt.canSubmit());
        assertFalse(consumptionReceipt.canIssueGrant());
        // The committed inspector is separate from the pre-consumption path.
        // Exact receipt, current mobile identity and current vetoes are mandatory.
        var committedV2 = withMobileAuthentication(authorization, () ->
                mobileSignature.inspectCommittedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt));
        assertEquals(mobileWins ? "MOBILE_COMMITTED_V2_RECEIPT_EVIDENCE_ONLY_NO_AUTHORITY" :
                "BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", committedV2.state());
        // Lost response recovery returns the exact immutable receipt only
        // for the winning V2 request; V1, unknown and nil requests are denied.
        var recoveredV2 = withMobileAuthentication(authorization, () ->
                mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope, v2Request));
        if (mobileWins) {
            assertEquals(consumptionReceipt, recoveredV2.orElseThrow());
            assertFalse(recoveredV2.orElseThrow().canTransfer());
            assertFalse(recoveredV2.orElseThrow().canSubmit());
            assertFalse(recoveredV2.orElseThrow().canReadHistoricalAnswers());
            assertEquals(recoveredV2, withMobileAuthentication(authorization, () ->
                    mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope, v2Request)));
        } else {
            assertTrue(recoveredV2.isEmpty());
        }
        for (UUID wrongRequest : List.of(consumptionRequest, UUID.randomUUID(), new UUID(0, 0))) {
            assertTrue(withMobileAuthentication(authorization, () ->
                    mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope,
                            wrongRequest)).isEmpty());
        }
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                withWebAuthentication(f.signerToken(), () ->
                        mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope, v2Request)));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_consumption_claims WHERE recommendation_id=?",
                Integer.class, rec));
        assertFalse(committedV2.canReadHistoricalAnswers());
        assertFalse(committedV2.canTransfer());
        assertFalse(committedV2.canSubmit());
        assertFalse(committedV2.canConsume());
        var rehearsal = withMobileAuthentication(authorization, () ->
                mobileSignature.rehearseRestrictedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt));
        assertEquals(mobileWins ? "MOBILE_RESTRICTED_V2_VALUES_VALIDATED_NO_AUTHORITY" :
                "BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", rehearsal.state());
        assertFalse(rehearsal.canReadHistoricalAnswers());
        assertFalse(rehearsal.canTransfer());
        assertFalse(rehearsal.canSubmit());
        assertFalse(rehearsal.canConsume());
        assertFalse(mapper.writeValueAsString(rehearsal).contains("NONDISCLOSABLE TEST ANSWER"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                withWebAuthentication(f.signerToken(), () ->
                        mobileSignature.rehearseRestrictedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt)));

        var fabricatedReceipt = new org.odk.platform.service.ExplicitMappingConsumptionService.Receipt(
                UUID.randomUUID(), v2Envelope.scope().mapping().identity().grantId(), rec, v2Request);
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                mobileSignature.inspectCommittedV2(TEST_PROJECT_ID, work, v2Envelope, fabricatedReceipt)).state());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                mobileSignature.rehearseRestrictedV2(TEST_PROJECT_ID, work, v2Envelope, fabricatedReceipt)).state());
        if (mobileWins) {
            var signedIdentity = v2Envelope.scope().mapping().identity();
            UUID attemptId = UUID.randomUUID();
            String newInstance = "uuid:" + UUID.randomUUID();
            UUID formId = jdbcTemplate.queryForObject("SELECT form_id FROM submissions WHERE id=?",
                    UUID.class, signedIdentity.sourceSubmissionId());
            var wireBinding = new org.odk.platform.service.ProtectedSubmissionCommitment.Binding(
                    TEST_PROJECT_ID, v2Envelope.scope().mapping().intendedActorId(), work,
                    signedIdentity.sourceSubmissionId(), signedIdentity.targetFormVersionId(),
                    attemptId, newInstance, org.odk.platform.service.RecordWorkService.WorkType.AMENDMENT);
            var parts = new org.springframework.util.LinkedMultiValueMap<String, org.springframework.web.multipart.MultipartFile>();
            parts.add("xml_submission_file", new org.springframework.mock.web.MockMultipartFile(
                    "xml_submission_file", "submission.xml", "text/xml",
                    m3Xml("2", newInstance, signedIdentity.sourceInstanceId(), "synthetic edited answer")
                            .replace("synthetic note", "").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            String wire = org.odk.platform.service.ProtectedSubmissionCommitment.fromMultipart(wireBinding, parts);
            // Independent fixed synthetic fixture framing; no server-side digest accessor.
            var deliveryBytes = new java.io.ByteArrayOutputStream();
            try (var out = new java.io.DataOutputStream(deliveryBytes)) {
                for (byte[] field : List.of(
                        "DATA_COLLECTOR_RESTRICTED_DELIVERY_CANDIDATE_V1".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.canonicalBytes(v2Envelope.scope()),
                        java.util.Base64.getUrlDecoder().decode(v2Envelope.signatureBase64Url()),
                        consumptionReceipt.receiptId().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                        consumptionReceipt.requestId().toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
                    out.writeInt(field.length);
                    out.write(field);
                }
                out.writeInt(1);
                for (String field : List.of("/data/name", "TEXT", "M3D4B2B NONDISCLOSABLE TEST ANSWER")) {
                    byte[] encoded = field.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    out.writeInt(encoded.length);
                    out.write(encoded);
                }
            }
            String deliveryCommitment = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(deliveryBytes.toByteArray()));
            // The native device bridge is a separate disposable JVM/run; the
            // existing hand-crafted XML acceptance and all its regressions stay unchanged.
            if (Boolean.getBoolean("u06.synthetic.device.native")) {
                assertTrue(committedQualification && Boolean.getBoolean("u06.synthetic.device.upload"));
                try {
                    exerciseNativeExplicitDeviceBridge(v2Envelope, consumptionReceipt, keyPair.getPublic(),
                            attemptId, deliveryCommitment);
                } catch (Exception | AssertionError failure) {
                    int line = java.util.Arrays.stream(failure.getStackTrace())
                            .filter(frame -> frame.getClassName().equals(OpenRosaRealHttpIntegrationTest.class.getName()))
                            .findFirst().map(StackTraceElement::getLineNumber).orElse(-1);
                    // Fixed diagnostic only; never emit fixture credentials, XML or answer values.
                    System.out.println("U06_NATIVE_BACKEND_FAILURE kind="+failure.getClass().getSimpleName()+" line="+line);
                    throw failure;
                }
                return;
            }
            java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence>
                    provenance = () -> mobileSignature.rehearseSubmissionV2(
                            TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt, attemptId, deliveryCommitment, parts);
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                    withMobileAuthentication(authorization, provenance).state());
            var goodXmlPart = parts.getFirst("xml_submission_file");
            String goodXml = new String(goodXmlPart.getBytes(), java.nio.charset.StandardCharsets.UTF_8);
            // No reserved attempt exists yet: the receipt itself must block
            // ordinary linked and headerless amendment intake.
            String bypassInstance = "uuid:" + UUID.randomUUID();
            String bypassXml = goodXml.replace(newInstance, bypassInstance);
            for (String header : new String[]{null, work.toString()}) {
                var deniedIntake = sendM3("POST", projectBase + "/submission",
                        multipartM3(bypassXml), header);
                assertEquals(409, deniedIntake.statusCode(), deniedIntake.body());
                assertTrue(deniedIntake.body().contains("Explicit amendment acceptance unavailable"));
            }
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM submissions WHERE instance_id=?", Integer.class, bypassInstance));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",
                    Integer.class, signedIdentity.sourceSubmissionId()));
            UUID reservationRequest = UUID.randomUUID();
            java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence>
                    reserve = () -> mobileSignature.rehearseAttemptReservationV2(
                            TEST_PROJECT_ID,work,v2Envelope,consumptionReceipt,reservationRequest,
                            newInstance,deliveryCommitment,parts);
            var reserved = withMobileAuthentication(authorization,reserve);
            assertEquals("MOBILE_V2_ATTEMPT_RESERVATION_REHEARSED_ROLLBACK_ONLY",reserved.state());
            assertFalse(reserved.canSubmit());
            assertFalse(reserved.canTransfer());
            assertFalse(reserved.canReadHistoricalAnswers());
            assertEquals(0,jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM protected_submission_attempts WHERE work_item_id=? OR client_request_id=?
                    """,Integer.class,work,reservationRequest));
            assertEquals(reserved,withMobileAuthentication(authorization,reserve));
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",withMobileAuthentication(authorization,() ->
                    mobileSignature.rehearseAttemptReservationV2(TEST_PROJECT_ID,work,v2Envelope,
                            fabricatedReceipt,reservationRequest,newInstance,deliveryCommitment,parts)).state());
            assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",withMobileAuthentication(authorization,() ->
                    mobileSignature.rehearseAttemptReservationV2(TEST_PROJECT_ID,work,v2Envelope,
                            consumptionReceipt,reservationRequest,signedIdentity.sourceInstanceId(),deliveryCommitment,parts)).state());
            parts.set("xml_submission_file",new org.springframework.mock.web.MockMultipartFile(
                    "xml_submission_file","submission.xml","text/xml",
                    goodXml.replace("</data>","<unexpected>synthetic</unexpected></data>")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            try {
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",withMobileAuthentication(authorization,reserve).state());
            } finally {
                parts.set("xml_submission_file",goodXmlPart);
            }
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM protected_submission_attempts WHERE work_item_id=?",Integer.class,work));
            assertEquals("READY",jdbcTemplate.queryForObject(
                    "SELECT state FROM record_work_items WHERE id=?",String.class,work));
            // Each negative case has its own matching persisted wire commitment.
            // Reject the content itself, not just a mismatch with the wire hash.
            for (String invalidXml : List.of(
                    goodXml.replace(signedIdentity.sourceInstanceId(), "uuid:" + UUID.randomUUID()),
                    goodXml.replace(newInstance, "uuid:" + UUID.randomUUID()),
                    goodXml.replace("version=\"2\"", "version=\"1\""),
                    goodXml.replace("</data>", "<unexpected>synthetic</unexpected></data>"),
                    goodXml.replace("</name>", "</name><name>duplicate</name>"),
                    goodXml.replace("<followUpNote></followUpNote>", "<followUpNote>unexpected edit</followUpNote>"))) {
                assertNotEquals(goodXml, invalidXml);
                parts.set("xml_submission_file", new org.springframework.mock.web.MockMultipartFile(
                        "xml_submission_file", "submission.xml", "text/xml",
                        invalidXml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                String invalidWire = org.odk.platform.service.ProtectedSubmissionCommitment.fromMultipart(wireBinding, parts);
                jdbcTemplate.update("""
                        INSERT INTO protected_submission_attempts
                        (work_item_id, attempt_id, client_request_id, project_id, actor_id,
                         source_submission_id, target_form_version_id, form_id, instance_id, wire_sha256)
                        VALUES (?,?,?,?,?,?,?,?,?,?)
                        """, work, attemptId, UUID.randomUUID(), TEST_PROJECT_ID,
                        v2Envelope.scope().mapping().intendedActorId(), signedIdentity.sourceSubmissionId(),
                        signedIdentity.targetFormVersionId(), formId, newInstance, invalidWire);
                try {
                    assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                            withMobileAuthentication(authorization, provenance).state());
                } finally {
                    jdbcTemplate.update("DELETE FROM protected_submission_attempts WHERE attempt_id=?", attemptId);
                    parts.set("xml_submission_file", goodXmlPart);
                }
            }
            jdbcTemplate.update("""
                    INSERT INTO protected_submission_attempts
                    (work_item_id, attempt_id, client_request_id, project_id, actor_id,
                     source_submission_id, target_form_version_id, form_id, instance_id, wire_sha256)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, work, attemptId, UUID.randomUUID(), TEST_PROJECT_ID,
                    v2Envelope.scope().mapping().intendedActorId(), signedIdentity.sourceSubmissionId(),
                    signedIdentity.targetFormVersionId(), formId, newInstance, wire);
            try {
                // Hold the original row as protected intake would. Evidence
                // rehearsal must wait for the source mutation to finish.
                var sourceProbeStarted = new java.util.concurrent.CountDownLatch(1);
                var sourceProbeFinished = new java.util.concurrent.CountDownLatch(1);
                var sourceProbePool = java.util.concurrent.Executors.newSingleThreadExecutor();
                try {
                    var sourceProbe = consumptionRollback.execute(tx -> {
                        assertEquals(signedIdentity.sourceSubmissionId(), jdbcTemplate.queryForObject(
                                "SELECT id FROM submissions WHERE id=? FOR UPDATE", UUID.class,
                                signedIdentity.sourceSubmissionId()));
                        var pending = sourceProbePool.submit(() -> {
                            sourceProbeStarted.countDown();
                            try {
                                return withMobileAuthentication(authorization, provenance);
                            } finally {
                                sourceProbeFinished.countDown();
                            }
                        });
                        try {
                            assertTrue(sourceProbeStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
                            assertFalse(sourceProbeFinished.await(250, java.util.concurrent.TimeUnit.MILLISECONDS),
                                    "Amendment provenance must wait for the original-submission lock");
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(interrupted);
                        }
                        return pending;
                    });
                    assertEquals("MOBILE_V2_BOUND_SUBMISSION_PROVENANCE_ONLY_NO_AUTHORITY",
                            sourceProbe.get(30, java.util.concurrent.TimeUnit.SECONDS).state());
                } finally {
                    sourceProbePool.shutdownNow();
                    assertTrue(sourceProbePool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS));
                }
                // The ordinary protected amendment gate rejects previously
                // archived originals. Identical source XML alone is insufficient.
                UUID archivedRevision = UUID.randomUUID();
                jdbcTemplate.update("""
                        INSERT INTO submission_versions
                        (id, submission_id, version_number, xml_content, instance_id, submitted_at)
                        SELECT ?, id, 1, xml_content, instance_id, CURRENT_TIMESTAMP
                        FROM submissions WHERE id=?
                        """, archivedRevision, signedIdentity.sourceSubmissionId());
                try {
                    assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                            withMobileAuthentication(authorization, provenance).state());
                    assertTrue(withMobileAuthentication(authorization, () ->
                            mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope,
                                    v2Request)).isEmpty());
                } finally {
                    jdbcTemplate.update("DELETE FROM submission_versions WHERE id=?", archivedRevision);
                }
                var verifiedProvenance = withMobileAuthentication(authorization, provenance);
                assertEquals("MOBILE_V2_BOUND_SUBMISSION_PROVENANCE_ONLY_NO_AUTHORITY", verifiedProvenance.state());
                assertFalse(verifiedProvenance.canSubmit());
                assertFalse(verifiedProvenance.canTransfer());
                assertFalse(verifiedProvenance.canReadHistoricalAnswers());
                String originalXmlBefore = jdbcTemplate.queryForObject(
                        "SELECT xml_content FROM submissions WHERE id=?",String.class,signedIdentity.sourceSubmissionId());
                java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence>
                        accept = () -> {
                    try {
                        return explicitAcceptance.rehearseExplicitAcceptanceV2(TEST_PROJECT_ID,work,v2Envelope,
                                consumptionReceipt,attemptId,deliveryCommitment,parts);
                    } catch (java.io.IOException failed) {
                        throw new java.io.UncheckedIOException(failed);
                    }
                };
                java.util.function.Supplier<org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence>
                        recoverCompletion = () -> explicitAcceptance.recoverExplicitCompletionV2(
                                TEST_PROJECT_ID,work,v2Envelope,consumptionReceipt,attemptId);
                assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",
                        withMobileAuthentication(authorization,recoverCompletion).state());
                var acceptance = withMobileAuthentication(authorization,accept);
                assertEquals("MOBILE_V2_AMENDMENT_ACCEPTANCE_REHEARSED_ROLLBACK_ONLY",acceptance.state());
                assertFalse(acceptance.canSubmit());
                assertFalse(acceptance.canReadHistoricalAnswers());
                // A second fresh transaction must see the original READY
                // work and unchanged bound attempt, not the temporary child.
                assertEquals(acceptance,withMobileAuthentication(authorization,accept));
                assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",
                        withMobileAuthentication(authorization,recoverCompletion).state());
                assertEquals(0,jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence
                        WHERE receipt_id=? OR attempt_id=? OR work_item_id=?
                        """,Integer.class,consumptionReceipt.receiptId(),attemptId,work));
                assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",
                        withMobileAuthentication(authorization,() ->
                                explicitAcceptance.recoverExplicitCompletionV2(TEST_PROJECT_ID,work,
                                        v2Envelope,fabricatedReceipt,attemptId)).state());
                assertEquals(originalXmlBefore,jdbcTemplate.queryForObject(
                        "SELECT xml_content FROM submissions WHERE id=?",String.class,signedIdentity.sourceSubmissionId()));
                assertEquals(0,jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,newInstance));
                assertEquals(0,jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,signedIdentity.sourceSubmissionId()));
                assertEquals(0,jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
                assertEquals("READY",jdbcTemplate.queryForObject(
                        "SELECT state FROM record_work_items WHERE id=?",String.class,work));
                assertEquals(1,jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM protected_submission_attempts
                        WHERE attempt_id=? AND wire_sha256=? AND accepted_submission_id IS NULL
                        """,Integer.class,attemptId,wire));
                parts.set("xml_submission_file",new org.springframework.mock.web.MockMultipartFile(
                        "xml_submission_file","submission.xml","text/xml",
                        goodXml.replace("</data>","<unexpected>synthetic</unexpected></data>")
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                try {
                    assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                            withMobileAuthentication(authorization,accept).state());
                } finally {
                    parts.set("xml_submission_file",goodXmlPart);
                }
                // Even a genuine reserved attempt and byte-exact bound package
                // cannot turn an inert V2 receipt into submission authority.
                var boundIntake = HttpRequest.newBuilder(localUri(projectBase + "/submission"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", authorization)
                        .header("X-DataCollector-Work-Item-Id", work.toString())
                        .header("X-DataCollector-Attempt-Id", attemptId.toString())
                        .header("Content-Type", "multipart/form-data; boundary=m3Boundary")
                        .POST(HttpRequest.BodyPublishers.ofString(multipartM3(goodXml)
                                .replace("filename=\"record.xml\"", "filename=\"submission.xml\""),
                                StandardCharsets.UTF_8)).build();
                var deniedBoundIntake = client.send(boundIntake, HttpResponse.BodyHandlers.ofString());
                assertEquals(409, deniedBoundIntake.statusCode(), deniedBoundIntake.body());
                assertTrue(deniedBoundIntake.body().contains("Explicit amendment acceptance unavailable"));
                assertEquals(0, jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM submissions WHERE instance_id=?", Integer.class, newInstance));
                assertEquals(0, jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",
                        Integer.class, signedIdentity.sourceSubmissionId()));
                assertEquals("READY", jdbcTemplate.queryForObject(
                        "SELECT state FROM record_work_items WHERE id=?", String.class, work));
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                        mobileSignature.rehearseSubmissionV2(TEST_PROJECT_ID, work, v2Envelope,
                                consumptionReceipt, attemptId, "0".repeat(64), parts)).state());
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                        mobileSignature.rehearseSubmissionV2(TEST_PROJECT_ID, work, v2Envelope,
                                consumptionReceipt, attemptId, null, parts)).state());
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                        mobileSignature.rehearseSubmissionV2(TEST_PROJECT_ID, work, v2Envelope,
                                fabricatedReceipt, attemptId, deliveryCommitment, parts)).state());
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                        mobileSignature.rehearseSubmissionV2(TEST_PROJECT_ID, work, v2Envelope,
                                consumptionReceipt, UUID.randomUUID(), deliveryCommitment, parts)).state());
                parts.set("xml_submission_file", new org.springframework.mock.web.MockMultipartFile(
                        "xml_submission_file", "submission.xml", "text/xml",
                        "<data>changed</data>".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY",
                        withMobileAuthentication(authorization, provenance).state());
                assertEquals(0, jdbcTemplate.queryForObject("""
                        SELECT COUNT(*) FROM protected_submission_attempts
                        WHERE attempt_id=? AND accepted_submission_id IS NOT NULL
                        """, Integer.class, attemptId));
                if (committedQualification) {
                    parts.set("xml_submission_file",goodXmlPart);
                    // Acceptance will be committed by the disposable HTTP
                    // controller using the real multipart parser and Basic filter.
                    // A test-classpath-only transport contract: real Basic auth,
                    // exact metadata, no-store, and no answer or child-ID response.
                    var query = java.util.Map.of("receiptId",consumptionReceipt.receiptId().toString(),
                            "requestId",consumptionReceipt.requestId().toString(),
                            "attemptId",attemptId.toString(),"wireSha256",wire,
                            "envelopeSha256",java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                                    .digest(org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.canonicalBytes(v2Envelope.scope()))),
                            "signatureSha256",java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                                    .digest(Base64.getUrlDecoder().decode(v2Envelope.signatureBase64Url()))));
                    syntheticCompletionHttp.register(new SyntheticCompletionController.Fixture(
                            TEST_PROJECT_ID,work,v2Envelope,consumptionReceipt,attemptId,deliveryCommitment,query));
                    org.odk.platform.service.ExplicitMappingMobileSignatureEvidenceService.Evidence recovered;
                    try {
                        String acceptanceUrl = projectBase + "/u06-synthetic-acceptance/" + work;
                        String multipart = multipartM3(goodXml)
                                .replace("filename=\"record.xml\"", "filename=\"submission.xml\"");
                        java.util.function.BiFunction<UUID,String,HttpRequest.Builder> upload = (attempt,uploadBody) ->
                                HttpRequest.newBuilder(localUri(acceptanceUrl)).timeout(Duration.ofSeconds(20))
                                        .header("X-DataCollector-Attempt-Id",attempt.toString())
                                        .header("X-U06-Synthetic-Receipt-Id",consumptionReceipt.receiptId().toString())
                                        .header("Content-Type","multipart/form-data; boundary=m3Boundary")
                                        .POST(HttpRequest.BodyPublishers.ofString(uploadBody,StandardCharsets.UTF_8));
                        assertEquals(401,client.send(upload.apply(attemptId,multipart).build(),
                                HttpResponse.BodyHandlers.discarding()).statusCode());
                        assertEquals(409,client.send(upload.apply(UUID.randomUUID(),multipart)
                                .header("Authorization",authorization).build(),
                                HttpResponse.BodyHandlers.discarding()).statusCode());
                        assertEquals(409,client.send(upload.apply(attemptId,multipart.replace(
                                "synthetic edited answer","different synthetic answer"))
                                .header("Authorization",authorization).build(),
                                HttpResponse.BodyHandlers.discarding()).statusCode());
                        // Read the durable, exact-bound state independently of the
                        // HTTP response. Run this before publication and again
                        // after the device's interrupted request, before retry.
                        java.util.concurrent.Callable<Void> verifyPending = () -> {
                            assertEquals("READY",jdbcTemplate.queryForObject(
                                    "SELECT state FROM record_work_items WHERE id=?",String.class,work));
                            assertEquals(originalXmlBefore,jdbcTemplate.queryForObject(
                                    "SELECT xml_content FROM submissions WHERE id=?",String.class,signedIdentity.sourceSubmissionId()));
                            assertEquals(0,jdbcTemplate.queryForObject(
                                    "SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,newInstance));
                            assertEquals(0,jdbcTemplate.queryForObject(
                                    "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,signedIdentity.sourceSubmissionId()));
                            assertEquals(0,jdbcTemplate.queryForObject(
                                    "SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
                            assertEquals(0,jdbcTemplate.queryForObject("""
                                    SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence
                                    WHERE receipt_id=? OR attempt_id=? OR work_item_id=?
                                    """,Integer.class,consumptionReceipt.receiptId(),attemptId,work));
                            assertEquals(1,jdbcTemplate.queryForObject("""
                                    SELECT COUNT(*) FROM protected_submission_attempts WHERE work_item_id=?
                                    """,Integer.class,work));
                            assertEquals(1,jdbcTemplate.queryForObject("""
                                    SELECT COUNT(*) FROM protected_submission_attempts
                                    WHERE work_item_id=? AND attempt_id=? AND wire_sha256=? AND instance_id=?
                                      AND accepted_submission_id IS NULL
                                    """,Integer.class,work,attemptId,wire,newInstance));
                            assertEquals(1,jdbcTemplate.queryForObject("""
                                    SELECT COUNT(*) FROM typed_mapping_consumption_claims
                                    WHERE receipt_id=? AND request_id=? AND recommendation_id=? AND grant_id=?
                                    """,Integer.class,consumptionReceipt.receiptId(),consumptionReceipt.requestId(),
                                    consumptionReceipt.recommendationId(),consumptionReceipt.grantId()));
                            assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",
                                    withMobileAuthentication(authorization,recoverCompletion).state());
                            return null;
                        };
                        verifyPending.call();
                        String bridgeDir = System.getProperty("u06.synthetic.device.bridge");
                        boolean deviceUpload = Boolean.getBoolean("u06.synthetic.device.upload");
                        if (deviceUpload) {
                            if (bridgeDir == null || bridgeDir.isBlank())
                                throw new IllegalStateException("Disposable device bridge required");
                            // Device mode publishes a still-READY synthetic fixture only
                            // after the runner has built and installed its test APKs.
                            // Disposable test runner only. Export no answers or private signing keys.
                            var dir = java.nio.file.Path.of(bridgeDir);
                            if (!java.nio.file.Files.isDirectory(dir))
                                throw new IllegalStateException("Synthetic bridge directory required");
                            var fixture = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
                            fixture.put("port",port);
                            fixture.put("deviceUpload",deviceUpload);
                            fixture.put("requiresInterruptedIngress",true);
                            fixture.put("xmlSha256",java.util.HexFormat.of().formatHex(
                                    MessageDigest.getInstance("SHA-256").digest(goodXmlPart.getBytes())));
                            fixture.put("project",TEST_PROJECT_ID.toString());
                            fixture.put("work",work.toString());
                            fixture.put("actor",v2Envelope.scope().mapping().intendedActorId().toString());
                            fixture.put("source",signedIdentity.sourceSubmissionId().toString());
                            fixture.put("target",signedIdentity.targetFormVersionId().toString());
                            fixture.put("sourceInstance",signedIdentity.sourceInstanceId());
                            fixture.put("instance",newInstance);
                            fixture.put("sourceXmlSha256",signedIdentity.sourceXmlSha256());
                            fixture.put("sourceXFormSha256",signedIdentity.sourceXFormSha256());
                            fixture.put("targetXFormSha256",signedIdentity.targetXFormSha256());
                            fixture.put("grant",consumptionReceipt.grantId().toString());
                            fixture.put("recommendation",consumptionReceipt.recommendationId().toString());
                            fixture.put("syntheticBasic",authorization.substring("Basic ".length()));
                            fixture.set("query",new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(query));
                            syntheticCompletionHttp.armInterruptedIngress(work);
                            java.nio.file.Files.writeString(dir.resolve("fixture.pending"),fixture.toString(),
                                    java.nio.file.StandardOpenOption.CREATE_NEW);
                            java.nio.file.Files.move(dir.resolve("fixture.pending"),dir.resolve("fixture.json"),
                                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                            long deadline = System.nanoTime() + java.time.Duration.ofMinutes(45).toNanos();
                            // The runner must first observe a genuine truncated
                            // TLS request at the disposable ingress. It then
                            // signals this JVM, which checks the independent
                            // database oracle before allowing the next process
                            // to retry the same reserved package. No grant is
                            // renewed and no signing lifetime is extended.
                            while (!java.nio.file.Files.isRegularFile(dir.resolve("ingress.interrupted")) &&
                                    System.nanoTime()<deadline) Thread.sleep(200);
                            assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("ingress.interrupted")),
                                    "Device must interrupt one incomplete explicit amendment request");
                            assertFalse(java.nio.file.Files.exists(dir.resolve("device.passed")));
                            verifyPending.call();
                            assertFalse(syntheticCompletionHttp.acceptanceResponseWasDelayed(work),
                                    "Incomplete ingress must not trigger committed acceptance");
                            syntheticCompletionHttp.releaseInterruptedIngress(work);
                            java.nio.file.Files.writeString(dir.resolve("retry.pending"),"READY_UNCHANGED\n",
                                    java.nio.file.StandardOpenOption.CREATE_NEW);
                            java.nio.file.Files.move(dir.resolve("retry.pending"),dir.resolve("retry.approved"),
                                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                            while (!java.nio.file.Files.isRegularFile(dir.resolve("device.passed")) &&
                                    System.nanoTime()<deadline) Thread.sleep(500);
                            assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("device.passed")),
                                    "Connected synthetic completion device did not finish");
                            assertTrue(syntheticCompletionHttp.verifiedResponseWasDelayed(work),
                                    "Device must interrupt one independently verified recovery response");
                        } else {
                            // Exercise the same test-only barrier and pending oracle
                            // in ordinary H2/PostgreSQL CI, without a device bridge.
                            syntheticCompletionHttp.armInterruptedIngress(work);
                            assertEquals(409,client.send(upload.apply(attemptId,multipart)
                                    .header("Authorization",authorization).build(),
                                    HttpResponse.BodyHandlers.discarding()).statusCode());
                            verifyPending.call();
                            syntheticCompletionHttp.releaseInterruptedIngress(work);
                            // Ordinary qualification still uses a real loopback
                            // HTTP timeout after committed acceptance.
                            assertThrows(java.net.http.HttpTimeoutException.class, () ->
                                    client.send(upload.apply(attemptId,multipart)
                                            .header("Authorization",authorization)
                                            .header("X-U06-Synthetic-Delay-Acceptance","once").build(),
                                            HttpResponse.BodyHandlers.discarding()));
                        }
                        assertTrue(syntheticCompletionHttp.acceptanceResponseWasDelayed(work),
                                "Timeout must occur after committed synthetic acceptance");
                        assertEquals("COMPLETED",jdbcTemplate.queryForObject(
                                "SELECT state FROM record_work_items WHERE id=?",String.class,work));
                        assertEquals(1,jdbcTemplate.queryForObject(
                                "SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence WHERE work_item_id=?",
                                Integer.class,work));
                        // No repeat submission is needed to recover completion.
                        recovered = withMobileAuthentication(authorization,recoverCompletion);
                        String completionUrl = projectBase + "/u06-synthetic-completion/" + work;
                        var requestJson = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(query);
                        var httpRecovery = HttpRequest.newBuilder(localUri(completionUrl))
                                .timeout(Duration.ofSeconds(20)).header("Authorization",authorization)
                                .header("Content-Type","application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(requestJson)).build();
                        var httpResult = client.send(httpRecovery,HttpResponse.BodyHandlers.ofString());
                        assertEquals(200,httpResult.statusCode(),httpResult.body());
                        assertTrue(httpResult.headers().firstValue("Cache-Control").orElse("").contains("no-store"));
                        var httpBody = new com.fasterxml.jackson.databind.ObjectMapper().readTree(httpResult.body());
                        assertEquals("MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY",httpBody.get("state").asText());
                        assertEquals(3,httpBody.size());
                        assertFalse(httpBody.get("canSubmit").asBoolean());
                        assertFalse(httpBody.get("canReadHistoricalAnswers").asBoolean());
                        assertEquals(httpResult.body(),client.send(httpRecovery,HttpResponse.BodyHandlers.ofString()).body());
                        var wrong = HttpRequest.newBuilder(localUri(completionUrl))
                                .timeout(Duration.ofSeconds(20)).header("Authorization",authorization)
                                .header("Content-Type","application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(requestJson.replace(wire,"0".repeat(64)))).build();
                        assertEquals(409,client.send(wrong,HttpResponse.BodyHandlers.ofString()).statusCode());
                        var anonymous = HttpRequest.newBuilder(localUri(completionUrl))
                                .timeout(Duration.ofSeconds(20)).header("Content-Type","application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(requestJson)).build();
                        assertEquals(401,client.send(anonymous,HttpResponse.BodyHandlers.ofString()).statusCode());
                        if (bridgeDir != null && !bridgeDir.isBlank() && !deviceUpload) {
                            // Disposable test runner only. Export no answers or private signing keys.
                            var dir = java.nio.file.Path.of(bridgeDir);
                            if (!java.nio.file.Files.isDirectory(dir))
                                throw new IllegalStateException("Synthetic bridge directory required");
                            var fixture = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
                            fixture.put("port",port);
                            fixture.put("project",TEST_PROJECT_ID.toString());
                            fixture.put("work",work.toString());
                            fixture.put("actor",v2Envelope.scope().mapping().intendedActorId().toString());
                            fixture.put("source",signedIdentity.sourceSubmissionId().toString());
                            fixture.put("target",signedIdentity.targetFormVersionId().toString());
                            fixture.put("sourceInstance",signedIdentity.sourceInstanceId());
                            fixture.put("instance",newInstance);
                            fixture.put("sourceXmlSha256",signedIdentity.sourceXmlSha256());
                            fixture.put("sourceXFormSha256",signedIdentity.sourceXFormSha256());
                            fixture.put("targetXFormSha256",signedIdentity.targetXFormSha256());
                            fixture.put("grant",consumptionReceipt.grantId().toString());
                            fixture.put("recommendation",consumptionReceipt.recommendationId().toString());
                            fixture.put("syntheticBasic",authorization.substring("Basic ".length()));
                            fixture.set("query",new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(query));
                            java.nio.file.Files.writeString(dir.resolve("fixture.pending"),fixture.toString(),
                                    java.nio.file.StandardOpenOption.CREATE_NEW);
                            java.nio.file.Files.move(dir.resolve("fixture.pending"),dir.resolve("fixture.json"),
                                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                            long deadline = System.nanoTime() + java.time.Duration.ofMinutes(45).toNanos();
                            while (!java.nio.file.Files.isRegularFile(dir.resolve("device.passed")) &&
                                    System.nanoTime()<deadline) Thread.sleep(500);
                            assertTrue(java.nio.file.Files.isRegularFile(dir.resolve("device.passed")),
                                    "Connected synthetic completion device did not finish");
                            assertTrue(syntheticCompletionHttp.verifiedResponseWasDelayed(work),
                                    "Device must interrupt one independently verified recovery response");
                        }
                    } finally { syntheticCompletionHttp.remove(work); }

                    assertEquals("MOBILE_V2_COMPLETION_EVIDENCE_ONLY_NO_AUTHORITY",recovered.state());
                    assertFalse(recovered.canSubmit());
                    assertFalse(recovered.canReadHistoricalAnswers());
                    assertEquals(recovered,withMobileAuthentication(authorization,recoverCompletion));
                    assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",withMobileAuthentication(authorization,() ->
                            explicitAcceptance.recoverExplicitCompletionV2(TEST_PROJECT_ID,work,v2Envelope,
                                    fabricatedReceipt,attemptId)).state());
                    assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",withMobileAuthentication(authorization,() ->
                            explicitAcceptance.recoverExplicitCompletionV2(TEST_PROJECT_ID,work,v2Envelope,
                                    consumptionReceipt,UUID.randomUUID())).state());
                    assertEquals(originalXmlBefore,jdbcTemplate.queryForObject(
                            "SELECT xml_content FROM submissions WHERE id=?",String.class,signedIdentity.sourceSubmissionId()));
                    assertEquals("COMPLETED",jdbcTemplate.queryForObject(
                            "SELECT state FROM record_work_items WHERE id=?",String.class,work));
                    assertEquals(1,jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,newInstance));
                    assertEquals(1,jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM submission_versions WHERE submission_id=?",Integer.class,signedIdentity.sourceSubmissionId()));
                    assertEquals(1,jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
                    assertEquals(1,jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence WHERE receipt_id=? AND attempt_id=?",
                            Integer.class,consumptionReceipt.receiptId(),attemptId));
                    // Exact HTTP replay acknowledges existing completion only.
                    var replay = client.send(boundIntake,HttpResponse.BodyHandlers.ofString());
                    assertEquals(201,replay.statusCode(),replay.body());
                    assertEquals(1,jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM submissions WHERE instance_id=?",Integer.class,newInstance));
                    assertEquals(1,jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM record_links WHERE work_item_id=?",Integer.class,work));
                    assertEquals(recovered,withMobileAuthentication(authorization,recoverCompletion));
                    var wrongSignature = new org.odk.platform.service.ExplicitMappingConsentBoundEnvelope.Envelope(
                            v2Envelope.scope(),java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]));
                    assertEquals("BLOCKED_EXPLICIT_COMPLETION_EVIDENCE",withMobileAuthentication(authorization,() ->
                            explicitAcceptance.recoverExplicitCompletionV2(TEST_PROJECT_ID,work,wrongSignature,
                                    consumptionReceipt,attemptId)).state());
                    var changedReplay = HttpRequest.newBuilder(localUri(projectBase + "/submission"))
                            .timeout(Duration.ofSeconds(20)).header("Authorization",authorization)
                            .header("X-DataCollector-Work-Item-Id",work.toString())
                            .header("X-DataCollector-Attempt-Id",attemptId.toString())
                            .header("Content-Type","multipart/form-data; boundary=m3Boundary")
                            .POST(HttpRequest.BodyPublishers.ofString(multipartM3(
                                    goodXml.replace("synthetic edited answer","changed synthetic answer"))
                                    .replace("filename=\"record.xml\"","filename=\"submission.xml\""),
                                    StandardCharsets.UTF_8)).build();
                    assertEquals(409,client.send(changedReplay,HttpResponse.BodyHandlers.ofString()).statusCode());
                    if ("PostgreSQL".equals(jdbcTemplate.execute(
                            (org.springframework.jdbc.core.ConnectionCallback<String>) connection ->
                                    connection.getMetaData().getDatabaseProductName()))) {
                        for (String mutation : List.of(
                                "UPDATE typed_mapping_v2_completion_evidence SET wire_sha256=wire_sha256 WHERE receipt_id=?",
                                "DELETE FROM typed_mapping_v2_completion_evidence WHERE receipt_id=?")) {
                            assertThrows(org.springframework.dao.DataAccessException.class,
                                    () -> jdbcTemplate.update(mutation,consumptionReceipt.receiptId()));
                        }
                        assertThrows(org.springframework.dao.DataAccessException.class,() ->
                                jdbcTemplate.execute("TRUNCATE TABLE typed_mapping_v2_completion_evidence"));
                    }
                    assertEquals(recovered,withMobileAuthentication(authorization,recoverCompletion));
                    return;
                }
            } finally {
                // The committed synthetic case intentionally retains immutable
                // evidence until the integration database is destroyed.
                if (Integer.valueOf(0).equals(jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM typed_mapping_v2_completion_evidence WHERE attempt_id=?",Integer.class,attemptId)))
                    jdbcTemplate.update("DELETE FROM protected_submission_attempts WHERE attempt_id=?", attemptId);
            }
        }
        if (mobileWins) {
            jdbcTemplate.update("INSERT INTO typed_mapping_key_revocations (key_id, revoked_by, reason) VALUES (?, ?, 'SECURITY')",
                    keyId, candidate.independentSignerId());
            try {
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                        mobileSignature.inspectCommittedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt)).state());
                assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                        mobileSignature.rehearseRestrictedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt)).state());
                assertTrue(withMobileAuthentication(authorization, () ->
                        mobileSignature.recoverCommittedReceiptV2(TEST_PROJECT_ID, work, v2Envelope,
                                v2Request)).isEmpty());
            } finally {
                jdbcTemplate.update("DELETE FROM typed_mapping_key_revocations WHERE key_id=?", keyId);
            }
        }

        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                () -> consume.apply(consumptionRequest)));
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                () -> consume.apply(UUID.randomUUID())));
        assertEquals(mobileWins ? 0 : 1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_explicit_consumptions WHERE recommendation_id=?",
                Integer.class, rec));
        assertEquals(mobileWins ? 1 : 0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_consent_bound_consumptions WHERE recommendation_id=?",
                Integer.class, rec));

        var withdrawReason = org.odk.platform.service.ExplicitMappingVerifiedConsentLedger.WithdrawalReason.SECURITY;
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                withWebAuthentication(f.reviewerToken(), () -> verifiedConsent.withdraw(
                        TEST_PROJECT_ID, work, rec, f.reviewerToken(), independentDigest, withdrawReason)));
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.signerToken(),
                () -> verifiedConsent.withdraw(TEST_PROJECT_ID, work, rec, f.signerToken(),
                        "9".repeat(64), withdrawReason)));
        var verifiedWithdrawal = withWebAuthentication(f.signerToken(), () -> verifiedConsent.withdraw(
                TEST_PROJECT_ID, work, rec, f.signerToken(), independentDigest, withdrawReason));
        assertEquals(verifiedWithdrawal, withWebAuthentication(f.signerToken(), () -> verifiedConsent.withdraw(
                TEST_PROJECT_ID, work, rec, f.signerToken(), independentDigest, withdrawReason)));
        assertFalse(verifiedWithdrawal.canTransfer());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                mobileSignature.rehearseRestrictedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt)).state());
        assertEquals("BLOCKED_MOBILE_SIGNATURE_OR_REGISTRY", withMobileAuthentication(authorization, () ->
                mobileSignature.inspectCommittedV2(TEST_PROJECT_ID, work, v2Envelope, consumptionReceipt)).state());
        assertFalse(withWebAuthentication(f.signerToken(), currentConsent));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_verified_consent WHERE recommendation_id=?", Integer.class, rec));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_verified_consent_withdrawals WHERE recommendation_id=?", Integer.class, rec));

        // Production PostgreSQL migrations enforce append-only history.
        // H2 is a disposable schema mirror and does not implement PL/pgSQL triggers.
        String databaseProduct = jdbcTemplate.execute(
                (org.springframework.jdbc.core.ConnectionCallback<String>) connection ->
                        connection.getMetaData().getDatabaseProductName());
        if ("PostgreSQL".equals(databaseProduct)) {
            for (String table : List.of("typed_mapping_verified_consent",
                    "typed_mapping_verified_consent_withdrawals",
                    "typed_mapping_consumption_claims",
                    mobileWins ? "typed_mapping_consent_bound_consumptions" : "typed_mapping_explicit_consumptions",
                    "typed_mapping_consent_bound_registry")) {
                for (String mutation : List.of(
                        "UPDATE " + table + " SET recommendation_id=recommendation_id WHERE recommendation_id=?",
                        "DELETE FROM " + table + " WHERE recommendation_id=?")) {
                    var rejected = assertThrows(org.springframework.dao.DataAccessException.class,
                            () -> jdbcTemplate.update(mutation, rec));
                    assertTrue(rejected.getMostSpecificCause().getMessage().contains("Verified consent ledger"),
                            rejected.toString());
                }
                var rejected = assertThrows(org.springframework.dao.DataAccessException.class,
                        () -> jdbcTemplate.execute("TRUNCATE TABLE " + table + " CASCADE"));
                assertTrue(rejected.getMostSpecificCause().getMessage().contains("Verified consent ledger"),
                        rejected.toString());
                assertEquals(1, jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM " + table + " WHERE recommendation_id=?", Integer.class, rec));
            }
        }

        var withdrawal = mapper.createObjectNode();
        withdrawal.put("consentEvidenceSha256", consentEvidence.get("evidenceSha256").asText());
        withdrawal.put("reason", "CONSENT_WITHDRAWN");
        var withdrawn = m3d4b2Post(consentUrl + "/withdraw", f.signerToken(), withdrawal.toString());
        assertEquals(200, withdrawn.statusCode(), withdrawn.body());
        assertEquals(withdrawn.body(), m3d4b2Post(consentUrl + "/withdraw", f.signerToken(), withdrawal.toString()).body());
        assertEquals("WITHDRAWN_NO_GRANT", mapper.readTree(m3d4b2Post(consentUrl + "/inspect",
                f.signerToken(), scope.toString()).body()).get("state").asText());
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () ->
                inspectExplicitAuthorizationAsWebUser(TEST_PROJECT_ID, work, rec,
                        f.signerToken(), authorizationScope));
        assertEquals(409, m3d4b2Post(consentUrl, f.signerToken(), attestation.toString()).statusCode());
        assertEquals("BLOCKED_EXPLICIT_CONTEXT_OR_REGISTRY_UNAVAILABLE",
                withWebAuthentication(f.signerToken(), verifyExplicit).state());
        var denial = mapper.createObjectNode();
        denial.put("clientRequestId", "explicit-veto-" + UUID.randomUUID());
        denial.put("reasonCode", "CONSENT_UNCLEAR");
        denial.put("recommendationEvidenceSha256", f.recommendationSha256());
        assertEquals(201, m3d4b2Post(m3d4b2bUrl(f), f.signerToken(), denial.toString()).statusCode());
        assertEquals(409, m3d4b2Post(base + "/explicit-endorsement", f.signerToken(), endorse.toString()).statusCode());
        rule.put("targetPath", "/data/another");
        assertEquals(409, m3d4b2Post(url, f.signerToken(), body.toString()).statusCode());
        rule.put("targetPath", "/data/name");
        body.put("sourceXFormSha256", "0".repeat(64));
        assertEquals(409, m3d4b2Post(url, f.signerToken(), body.toString()).statusCode());
    }

    @Test
    void m3d4b2b2bChangedRecommendationOrFinalDenialVetoesNativeProof()
            throws Exception {
        var f = m3d4b2bFixture();
        String url = m3d4b2b2bNativeUrl(f);
        UUID reviewId = UUID.fromString(f.recommendationId());

        try {
            jdbcTemplate.update("""
                UPDATE typed_mapping_review_fields SET disposition = 'LEAVE_EMPTY'
                WHERE recommendation_id = ? AND target_path = '/data/name'
                """, reviewId);
            var corrupted = m3d4bReviewerGet(url, f.signerToken());
            assertEquals(409, corrupted.statusCode(),
                "Modified reviewer fields must fail digest validation");
        } finally {
            jdbcTemplate.update("""
                UPDATE typed_mapping_review_fields
                SET disposition = 'ESCALATE_FOR_RULE_REVIEW'
                WHERE recommendation_id = ? AND target_path = '/data/name'
                """, reviewId);
        }
        assertEquals(200, m3d4bReviewerGet(url, f.signerToken()).statusCode());
        var payload = new com.fasterxml.jackson.databind.ObjectMapper()
            .createObjectNode();
        payload.put("clientRequestId", "native-veto-" + UUID.randomUUID());
        payload.put("reasonCode", "SCHEMA_UNSAFE");
        payload.put("recommendationEvidenceSha256", f.recommendationSha256());
        var denied = m3d4b2Post(
            m3d4b2bUrl(f), f.signerToken(), payload.toString());
        assertEquals(201, denied.statusCode(), denied.body());
        assertEquals(409, m3d4bReviewerGet(
            url, f.signerToken()).statusCode(),
            "Independent final denial is a veto even for native candidates");
    }

    private record M3D4C2ATestGrant(
        M3D4B2BFixture fixture,
        org.odk.platform.service.SignedMappingGrantVerifier.SignedGrant signed,
        java.security.KeyPair keys,
        java.time.Instant clock) { }

    /**
     * This fixture signs test-only inert metadata. It never creates an issuer
     * API or a production private key. No source answers leave the database.
     */
    private M3D4C2ATestGrant m3d4c2aSyntheticSignedGrant() throws Exception {
        M3D4B2BFixture f = m3d4b2bFixture();
        UUID reviewerId = jdbcTemplate.queryForObject(
            "SELECT reviewer_user_id FROM typed_mapping_review_recommendations WHERE id = ?",
            UUID.class, UUID.fromString(f.recommendationId()));
        UUID signerId = jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE username = 'm3d4b2b_final_web_authorizer'",
            UUID.class);
        UUID sourceId = jdbcTemplate.queryForObject(
            "SELECT source_submission_id FROM record_work_items WHERE id = ?",
            UUID.class, UUID.fromString(f.workId()));
        UUID targetId = jdbcTemplate.queryForObject(
            "SELECT target_form_version_id FROM record_work_items WHERE id = ?",
            UUID.class, UUID.fromString(f.workId()));
        var ctxResponse = m3d4bReviewerGet(
            m3d4b2Endpoint(f.workId()) + "/context", f.reviewerToken());
        assertEquals(200, ctxResponse.statusCode(), ctxResponse.body());
        var ctx = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(ctxResponse.body());
        var clock = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var grant = new org.odk.platform.service.SignedMappingGrantVerifier.Grant(
            UUID.randomUUID(), TEST_PROJECT_ID, UUID.fromString(f.workId()),
            UUID.fromString(f.recommendationId()), sourceId, targetId,
            reviewerId, signerId, f.originalInstanceId(),
            ctx.get("sourceXmlSha256").asText(),
            ctx.get("sourceXFormSha256").asText(),
            ctx.get("targetXFormSha256").asText(),
            f.recommendationSha256(),
            "m3d4c2a-test-key-" + UUID.randomUUID(),
            clock.minusSeconds(90), clock.minusSeconds(30),
            clock.plusSeconds(3600),
            List.of(new org.odk.platform.service.SignedMappingGrantVerifier.FieldRule(
                "/data/name",
                org.odk.platform.service.SignedMappingGrantVerifier.NativeType.TEXT)));
        var keys = java.security.KeyPairGenerator.getInstance("Ed25519")
            .generateKeyPair();
        var signer = java.security.Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update(
            org.odk.platform.service.SignedMappingGrantVerifier.canonicalBytes(grant));
        var signed = new org.odk.platform.service.SignedMappingGrantVerifier.SignedGrant(
            grant, Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()));
        return new M3D4C2ATestGrant(f, signed, keys, clock);
    }

    private String m3d4c2aHex(byte[] data) throws Exception {
        return java.util.HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(data));
    }

    private void m3d4c2aRegisterSynthetic(
        M3D4C2ATestGrant fixture) throws Exception {
        var g = fixture.signed().grant();
        java.sql.Timestamp from = java.sql.Timestamp.from(
            fixture.clock().minusSeconds(3600));
        java.sql.Timestamp until = java.sql.Timestamp.from(
            fixture.clock().plusSeconds(86400));
        jdbcTemplate.update("""
            INSERT INTO typed_mapping_trust_keys
            (key_id, project_id, public_key_spki,
             valid_from, valid_until, registered_by)
            VALUES (?, ?, ?, ?, ?, ?)
            """, g.signingKeyId(), g.projectId(),
            fixture.keys().getPublic().getEncoded(), from, until, g.finalSignerId());
        jdbcTemplate.update("""
            INSERT INTO typed_mapping_signed_grant_registry
            (grant_id, project_id, work_item_id, recommendation_id,
             signing_key_id, source_submission_id, target_form_version_id,
             original_reviewer_id, final_signer_id, source_instance_id,
             source_xml_sha256, source_xform_sha256, target_xform_sha256,
             recommendation_evidence_sha256, canonical_envelope_sha256,
             signature_sha256, issued_at, not_before, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, g.grantId(), g.projectId(), g.workId(), g.recommendationId(),
            g.signingKeyId(), g.sourceSubmissionId(), g.targetFormVersionId(),
            g.originalReviewerId(), g.finalSignerId(), g.sourceInstanceId(),
            g.sourceXmlSha256(), g.sourceXFormSha256(), g.targetXFormSha256(),
            g.recommendationEvidenceSha256(),
            m3d4c2aHex(org.odk.platform.service.SignedMappingGrantVerifier
                .canonicalBytes(g)),
            m3d4c2aHex(Base64.getUrlDecoder()
                .decode(fixture.signed().signatureBase64Url())),
            java.sql.Timestamp.from(g.issuedAt()),
            java.sql.Timestamp.from(g.notBefore()),
            java.sql.Timestamp.from(g.expiresAt()));
        jdbcTemplate.update("""
            INSERT INTO typed_mapping_registered_grant_fields
                (grant_id, field_path, native_type)
            VALUES (?, '/data/name', 'TEXT')
            """, g.grantId());
    }

    @Test
    void m3d4c2aUnknownOrRegisteredSyntheticGrantNeverAuthorizesTransfer()
            throws Exception {
        var fixture = m3d4c2aSyntheticSignedGrant();
        var grant = fixture.signed().grant();

        // A genuinely signed envelope alone is not in the trusted registry.
        var unknown = typedGrantRegistry.inspect(
            fixture.signed(), fixture.clock());
        assertEquals("BLOCKED_UNREGISTERED_TRUST_KEY", unknown.state());
        assertFalse(unknown.canReadHistoricalAnswers());
        assertFalse(unknown.canTransfer());
        assertFalse(unknown.canFinalize());
        assertFalse(unknown.canSubmit());

        jdbcTemplate.update("""
            INSERT INTO typed_mapping_trust_keys
            (key_id, project_id, public_key_spki,
             valid_from, valid_until, registered_by)
            VALUES (?, ?, ?, ?, ?, ?)
            """, grant.signingKeyId(), grant.projectId(),
            fixture.keys().getPublic().getEncoded(),
            java.sql.Timestamp.from(fixture.clock().minusSeconds(3600)),
            java.sql.Timestamp.from(fixture.clock().plusSeconds(3600)),
            grant.finalSignerId());
        assertEquals("BLOCKED_GRANT_NOT_REGISTERED_OR_WORK_CHANGED",
            typedGrantRegistry.inspect(fixture.signed(), fixture.clock()).state());

        jdbcTemplate.update("DELETE FROM typed_mapping_trust_keys WHERE key_id = ?",
            grant.signingKeyId());
        m3d4c2aRegisterSynthetic(fixture);
        var verified = typedGrantRegistry.inspect(
            fixture.signed(), fixture.clock());
        assertEquals("VERIFIED_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT",
            verified.state());
        assertFalse(verified.canReadHistoricalAnswers());
        assertFalse(verified.canTransfer());
        assertFalse(verified.canFinalize());
        assertFalse(verified.canSubmit());
        assertEquals("BLOCKED_NOT_YET_VALID_OR_EXPIRED",
            typedGrantRegistry.inspect(
                fixture.signed(), fixture.clock().plusSeconds(3601)).state());

        jdbcTemplate.update("""
            INSERT INTO typed_mapping_grant_revocations
                (grant_id, revoked_by, reason)
            VALUES (?, ?, 'CONSENT_WITHDRAWN')
            """, grant.grantId(), grant.finalSignerId());
        assertEquals("BLOCKED_REVOKED_OR_DENIED",
            typedGrantRegistry.inspect(fixture.signed(), fixture.clock()).state());
    }

    @Test
    void m3d4c2aKeyRevocationAndChangedReviewerRoleFailClosed()
            throws Exception {
        var fixture = m3d4c2aSyntheticSignedGrant();
        m3d4c2aRegisterSynthetic(fixture);
        var g = fixture.signed().grant();
        assertEquals("VERIFIED_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT",
            typedGrantRegistry.inspect(
                fixture.signed(), fixture.clock()).state());

        UUID reviewer = g.originalReviewerId();
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, g.projectId(), reviewer);
            assertEquals("BLOCKED_GRANT_NOT_REGISTERED_OR_WORK_CHANGED",
                typedGrantRegistry.inspect(
                    fixture.signed(), fixture.clock()).state());
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, g.projectId(), reviewer);
        }
        assertEquals("VERIFIED_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT",
            typedGrantRegistry.inspect(
                fixture.signed(), fixture.clock()).state());

        jdbcTemplate.update("""
            INSERT INTO typed_mapping_key_revocations
            (key_id, revoked_by, reason)
            VALUES (?, ?, 'KEY_COMPROMISE')
            """, g.signingKeyId(), g.finalSignerId());
        assertEquals("BLOCKED_REVOKED_OR_DENIED",
            typedGrantRegistry.inspect(
                fixture.signed(), fixture.clock()).state());
        assertFalse(typedGrantRegistry.inspect(
            fixture.signed(), fixture.clock()).canTransfer());
    }

    @Test
    void m3d4c2aFinalDenialAndSourceMutationVetoRegisteredTestEnvelope()
            throws Exception {
        var fixture = m3d4c2aSyntheticSignedGrant();
        m3d4c2aRegisterSynthetic(fixture);
        var g = fixture.signed().grant();
        assertEquals("VERIFIED_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT",
            typedGrantRegistry.inspect(
                fixture.signed(), fixture.clock()).state());

        UUID source = g.sourceSubmissionId();
        String sourceXml = jdbcTemplate.queryForObject(
            "SELECT xml_content FROM submissions WHERE id = ?", String.class, source);
        try {
            jdbcTemplate.update("""
                UPDATE submissions SET xml_content = ?
                WHERE id = ?
                """, sourceXml.replace("NONDISCLOSABLE TEST ANSWER",
                        "CHANGED SYNTHETIC ANSWER"), source);
            assertEquals("BLOCKED_LIVE_SOURCE_OR_REGISTRY_DRIFT",
                typedGrantRegistry.inspect(
                    fixture.signed(), fixture.clock()).state());
        } finally {
            jdbcTemplate.update("UPDATE submissions SET xml_content = ? WHERE id = ?",
                sourceXml, source);
        }

        var denial = new com.fasterxml.jackson.databind.ObjectMapper()
            .createObjectNode();
        denial.put("clientRequestId", "revoked-review-" + UUID.randomUUID());
        denial.put("reasonCode", "CONSENT_UNCLEAR");
        denial.put("recommendationEvidenceSha256",
            fixture.fixture().recommendationSha256());
        var denied = m3d4b2Post(m3d4b2bUrl(fixture.fixture()),
            fixture.fixture().signerToken(), denial.toString());
        assertEquals(201, denied.statusCode(), denied.body());
        assertEquals("BLOCKED_REVOKED_OR_DENIED",
            typedGrantRegistry.inspect(
                fixture.signed(), fixture.clock()).state());
    }

    private String m3d4c2b1RevocationUrl(String resource) {
        return "http://127.0.0.1:" + port + "/api/projects/" +
            TEST_PROJECT_ID + "/typed-mapping-revocations/" + resource;
    }

    @Test
    void m3d4c2b1GrantRevocationIsPermanentAndIdempotent() throws Exception {
        var fixture = m3d4c2aSyntheticSignedGrant();
        m3d4c2aRegisterSynthetic(fixture);
        var g = fixture.signed().grant();
        String url = m3d4c2b1RevocationUrl("grants/" + g.grantId());
        assertEquals("VERIFIED_SIGNATURE_ONLY_NO_OPERATIONAL_GRANT",
            typedGrantRegistry.inspect(fixture.signed(), fixture.clock()).state());

        var request = "{\"reasonCode\":\"CONSENT_WITHDRAWN\"}";
        var revoke = m3d4b2Post(url, fixture.fixture().signerToken(), request);
        assertEquals(201, revoke.statusCode(), revoke.body());
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(revoke.body());
        assertEquals("REVOKED_PERMANENT_NO_GRANT", json.get("state").asText());
        assertEquals("GRANT", json.get("subjectType").asText());
        assertEquals(g.grantId().toString(), json.get("subjectId").asText());
        assertEquals("CONSENT_WITHDRAWN", json.get("reasonCode").asText());
        assertFalse(json.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(json.get("canTransfer").asBoolean());
        assertFalse(json.get("canFinalize").asBoolean());
        assertFalse(json.get("canSubmit").asBoolean());
        assertFalse(revoke.body().contains("NONDISCLOSABLE TEST ANSWER"));
        assertEquals("BLOCKED_REVOKED_OR_DENIED",
            typedGrantRegistry.inspect(fixture.signed(), fixture.clock()).state());

        var same = m3d4b2Post(url, fixture.fixture().signerToken(), request);
        assertEquals(201, same.statusCode(), same.body());
        assertEquals(json.get("revokedAt").asText(),
            new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(same.body()).get("revokedAt").asText());

        var rewrite = m3d4b2Post(url, fixture.fixture().signerToken(),
            "{\"reasonCode\":\"SCHEMA_DRIFT\"}");
        assertEquals(409, rewrite.statusCode(), rewrite.body());
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM typed_mapping_grant_revocations
                WHERE grant_id = ? AND reason = 'CONSENT_WITHDRAWN'
                """, Integer.class, g.grantId()));
        assertEquals("BLOCKED_REVOKED_OR_DENIED",
            typedGrantRegistry.inspect(fixture.signed(), fixture.clock()).state());
    }

    @Test
    void m3d4c2b1KeyCompromiseRevocationSurvivesWorkCancellation() throws Exception {
        var fixture = m3d4c2aSyntheticSignedGrant();
        m3d4c2aRegisterSynthetic(fixture);
        var g = fixture.signed().grant();
        String url = m3d4c2b1RevocationUrl("keys/" + g.signingKeyId());
        jdbcTemplate.update("""
            UPDATE record_work_items SET state = 'CANCELLED',
                updated_at = CURRENT_TIMESTAMP WHERE id = ?
            """, g.workId());
        var revoke = m3d4b2Post(url, fixture.fixture().signerToken(),
            "{\"reasonCode\":\"KEY_COMPROMISE\"}");
        assertEquals(201, revoke.statusCode(), revoke.body());
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
            .readTree(revoke.body());
        assertEquals("KEY", json.get("subjectType").asText());
        assertEquals(g.signingKeyId(), json.get("subjectId").asText());
        assertEquals("REVOKED_PERMANENT_NO_GRANT", json.get("state").asText());
        assertFalse(json.get("canReadHistoricalAnswers").asBoolean());
        assertFalse(json.get("canTransfer").asBoolean());
        assertFalse(json.get("canSubmit").asBoolean());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_revocations WHERE key_id = ?
            """, Integer.class, g.signingKeyId()));
        assertTrue(typedGrantRegistry.inspect(fixture.signed(), fixture.clock())
            .state().startsWith("BLOCKED_"));
        var replay = m3d4b2Post(url, fixture.fixture().signerToken(),
            "{\"reasonCode\":\"KEY_COMPROMISE\"}");
        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals(json.get("revokedAt").asText(),
            new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(replay.body()).get("revokedAt").asText());
        assertEquals(409, m3d4b2Post(url, fixture.fixture().signerToken(),
            "{\"reasonCode\":\"KEY_ROTATION\"}").statusCode());
    }

    @Test
    void m3d4c2b1OnlyCurrentWebProjectAdminCanRevoke() throws Exception {
        var fixture = m3d4c2aSyntheticSignedGrant();
        m3d4c2aRegisterSynthetic(fixture);
        var g = fixture.signed().grant();
        String grantUrl = m3d4c2b1RevocationUrl("grants/" + g.grantId());
        String keyUrl = m3d4c2b1RevocationUrl("keys/" + g.signingKeyId());
        String grantBody = "{\"reasonCode\":\"SECURITY\"}";
        String keyBody = "{\"reasonCode\":\"SECURITY\"}";
        var anon = m3d4b2Post(grantUrl, null, grantBody);
        assertTrue(anon.statusCode() == 401 || anon.statusCode() == 403);
        var mobile = m3d4b2Post(keyUrl, authorization, keyBody);
        assertTrue(mobile.statusCode() == 401 || mobile.statusCode() == 403);
        assertEquals(404, m3d4b2Post(grantUrl,
            fixture.fixture().reviewerToken(), grantBody).statusCode());
        assertEquals(404, m3d4b2Post(keyUrl,
            fixture.fixture().reviewerToken(), keyBody).statusCode());

        UUID admin = g.finalSignerId();
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, admin);
            assertEquals(404, m3d4b2Post(grantUrl,
                fixture.fixture().signerToken(), grantBody).statusCode());
            assertEquals(404, m3d4b2Post(keyUrl,
                fixture.fixture().signerToken(), keyBody).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, admin);
        }
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_grant_revocations
            WHERE grant_id = ?
            """, Integer.class, g.grantId()));
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_revocations
            WHERE key_id = ?
            """, Integer.class, g.signingKeyId()));

        assertEquals(404, m3d4b2Post(
            "http://127.0.0.1:" + port + "/api/projects/" + UUID.randomUUID() +
            "/typed-mapping-revocations/grants/" + g.grantId(),
            fixture.fixture().signerToken(), grantBody).statusCode());
        assertEquals(400, m3d4b2Post(keyUrl,
            fixture.fixture().signerToken(), "{\"reasonCode\":\"GRANT_TRANSFER\"}")
            .statusCode());
        assertEquals(404, m3d4b2Post(m3d4c2b1RevocationUrl(
            "grants/" + UUID.randomUUID()),
            fixture.fixture().signerToken(), grantBody).statusCode());
    }

    private String m3d4c2b2aKeyReviewUrl() {
        return "http://127.0.0.1:" + port + "/api/projects/" +
            TEST_PROJECT_ID + "/typed-key-enrollment-requests";
    }

    private com.fasterxml.jackson.databind.node.ObjectNode m3d4c2b2aProposal(
            String keyId, String clientId) throws Exception {
        var publicPair = java.security.KeyPairGenerator.getInstance("Ed25519")
            .generateKeyPair();
        var json = new com.fasterxml.jackson.databind.ObjectMapper()
            .createObjectNode();
        json.put("clientRequestId", clientId);
        json.put("proposedKeyId", keyId);
        json.put("purpose", "ROTATION_REVIEW");
        json.put("publicKeySpkiBase64Url",
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(publicPair.getPublic().getEncoded()));
        return json;
    }

    @Test
    void m3d4c2b2aIndependentPublicKeyReviewCannotActivateTrust() throws Exception {
        String requester = m3d4bReviewerToken();
        String independentAdmin = m3d4b2bFinalSignerToken();
        String endpoint = m3d4c2b2aKeyReviewUrl();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String keyId = "test-ed25519-review-" + UUID.randomUUID();
        var body = m3d4c2b2aProposal(keyId, "propose-" + UUID.randomUUID());
        var created = m3d4b2Post(endpoint, requester, body.toString());
        assertEquals(201, created.statusCode(), created.body());
        var proposal = mapper.readTree(created.body());
        String requestId = proposal.get("requestId").asText();
        String sha = proposal.get("requestEvidenceSha256").asText();
        assertEquals("UNTRUSTED_PUBLIC_KEY_PROPOSAL_ONLY",
            proposal.get("state").asText());
        assertEquals(keyId, proposal.get("proposedKeyId").asText());
        assertTrue(sha.matches("[0-9a-f]{64}"));
        assertFalse(proposal.get("trustedKeyRegistered").asBoolean());
        assertFalse(proposal.get("canIssueGrant").asBoolean());
        assertFalse(proposal.get("canTransfer").asBoolean());
        assertFalse(proposal.get("canSubmit").asBoolean());
        assertFalse(created.body().contains("publicKeySpkiBase64Url"));

        var retry = m3d4b2Post(endpoint, requester, body.toString());
        assertEquals(201, retry.statusCode(), retry.body());
        assertEquals(requestId,
            mapper.readTree(retry.body()).get("requestId").asText());

        var changed = body.deepCopy();
        changed.put("purpose", "COMPROMISE_REPLACEMENT");
        assertEquals(409, m3d4b2Post(endpoint,
            requester, changed.toString()).statusCode());

        String url = endpoint + "/" + requestId;
        assertEquals(404, m3d4bReviewerGet(
            url + "/review-context", requester).statusCode());
        var context = m3d4bReviewerGet(
            url + "/review-context", independentAdmin);
        assertEquals(200, context.statusCode(), context.body());
        var reviewContext = mapper.readTree(context.body());
        assertEquals(sha, reviewContext.get("requestEvidenceSha256").asText());
        assertEquals("ELIGIBLE_TO_REVIEW_UNTRUSTED_KEY_ONLY",
            reviewContext.get("state").asText());
        assertNotEquals(reviewContext.get("originalRequesterId").asText(),
            reviewContext.get("independentReviewerId").asText());

        var review = mapper.createObjectNode();
        review.put("disposition", "REQUIRES_OFFLINE_KEY_CEREMONY");
        review.put("requestEvidenceSha256", sha);
        var reviewed = m3d4b2Post(url + "/reviews",
            independentAdmin, review.toString());
        assertEquals(201, reviewed.statusCode(), reviewed.body());
        var result = mapper.readTree(reviewed.body());
        assertEquals("OFFLINE_CEREMONY_REQUIRED_NO_TRUST",
            result.get("state").asText());
        assertFalse(result.get("trustedKeyRegistered").asBoolean());
        assertFalse(result.get("canIssueGrant").asBoolean());
        assertFalse(result.get("canTransfer").asBoolean());
        assertFalse(result.get("canSubmit").asBoolean());
        assertTrue(result.get("reviewEvidenceSha256").asText()
            .matches("[0-9a-f]{64}"));
        assertEquals(201, m3d4b2Post(url + "/reviews",
            independentAdmin, review.toString()).statusCode());
        var reversed = review.deepCopy();
        reversed.put("disposition", "REJECTED");
        assertEquals(409, m3d4b2Post(url + "/reviews",
            independentAdmin, reversed.toString()).statusCode());

        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_enrollment_requests
            WHERE id = ?
            """, Integer.class, UUID.fromString(requestId)));
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_enrollment_reviews
            WHERE request_id = ? AND disposition = 'REQUIRES_OFFLINE_KEY_CEREMONY'
            """, Integer.class, UUID.fromString(requestId)));
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id = ?
            """, Integer.class, keyId));
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_signed_grant_registry
            WHERE signing_key_id = ?
            """, Integer.class, keyId));
    }

    @Test
    void m3d4c2b2aSelfReviewAndStaleEnrollmentEvidenceFailClosed()
            throws Exception {
        String admin = m3d4b2bFinalSignerToken();
        String url = m3d4c2b2aKeyReviewUrl();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String keyId = "test-self-review-" + UUID.randomUUID();
        var body = m3d4c2b2aProposal(keyId, "self-" + UUID.randomUUID());
        var response = m3d4b2Post(url, admin, body.toString());
        assertEquals(201, response.statusCode(), response.body());
        var json = mapper.readTree(response.body());
        String requestId = json.get("requestId").asText();
        String reviewUrl = url + "/" + requestId + "/reviews";
        var decision = mapper.createObjectNode();
        decision.put("disposition", "REQUIRES_OFFLINE_KEY_CEREMONY");
        decision.put("requestEvidenceSha256",
            json.get("requestEvidenceSha256").asText());
        assertEquals(409, m3d4b2Post(reviewUrl, admin,
            decision.toString()).statusCode());
        assertEquals(409, m3d4bReviewerGet(
            url + "/" + requestId + "/review-context", admin).statusCode());

        String requester = m3d4bReviewerToken();
        String otherKey = "test-review-evidence-" + UUID.randomUUID();
        var second = m3d4b2Post(url, requester,
            m3d4c2b2aProposal(otherKey, "review-" + UUID.randomUUID()).toString());
        assertEquals(201, second.statusCode(), second.body());
        var secondJson = mapper.readTree(second.body());
        String secondUrl = url + "/" + secondJson.get("requestId").asText();
        var stale = mapper.createObjectNode();
        stale.put("disposition", "REJECTED");
        stale.put("requestEvidenceSha256", "f".repeat(64));
        assertEquals(409, m3d4b2Post(
            secondUrl + "/reviews", admin, stale.toString()).statusCode());

        UUID proposal = UUID.fromString(secondJson.get("requestId").asText());
        try {
            jdbcTemplate.update("""
                UPDATE typed_mapping_key_enrollment_requests
                SET purpose = 'NEW_PROJECT_PILOT' WHERE id = ?
                """, proposal);
            assertEquals(409, m3d4bReviewerGet(
                secondUrl + "/review-context", admin).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE typed_mapping_key_enrollment_requests
                SET purpose = 'ROTATION_REVIEW' WHERE id = ?
                """, proposal);
        }
        assertEquals(200, m3d4bReviewerGet(
            secondUrl + "/review-context", admin).statusCode());
        UUID requesterId = secondJson.get("requesterId") == null ?
            jdbcTemplate.queryForObject(
                "SELECT requester_user_id FROM typed_mapping_key_enrollment_requests WHERE id = ?",
                UUID.class, proposal) :
            UUID.fromString(secondJson.get("requesterId").asText());
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, requesterId);
            assertEquals(409, m3d4b2Post(secondUrl + "/reviews",
                admin, stale.toString()).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, requesterId);
        }
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_enrollment_reviews
            WHERE request_id = ?
            """, Integer.class, proposal));
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id = ?
            """, Integer.class, otherKey));
    }

    @Test
    void m3d4c2b2aMobileAnonymousAndMalformedKeysCannotEnterTrustReview()
            throws Exception {
        String url = m3d4c2b2aKeyReviewUrl();
        String requester = m3d4bReviewerToken();
        String admin = m3d4b2bFinalSignerToken();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String keyId = "test-denials-" + UUID.randomUUID();
        var body = m3d4c2b2aProposal(keyId, "deny-" + UUID.randomUUID());
        var anonymous = m3d4b2Post(url, null, body.toString());
        assertTrue(anonymous.statusCode() == 401 || anonymous.statusCode() == 403);
        var mobile = m3d4b2Post(url, authorization, body.toString());
        assertTrue(mobile.statusCode() == 401 || mobile.statusCode() == 403);

        var forged = body.deepCopy();
        forged.put("publicKeySpkiBase64Url",
            Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[44]));
        assertEquals(400, m3d4b2Post(url, requester,
            forged.toString()).statusCode());
        var wrongPurpose = body.deepCopy();
        wrongPurpose.put("purpose", "ACTIVATE_TRANSFER");
        assertEquals(400, m3d4b2Post(url, requester,
            wrongPurpose.toString()).statusCode());

        var created = m3d4b2Post(url, requester, body.toString());
        assertEquals(201, created.statusCode(), created.body());
        var proposal = mapper.readTree(created.body());
        String reviewUrl = url + "/" + proposal.get("requestId").asText();
        var review = mapper.createObjectNode();
        review.put("disposition", "ACTIVATE_KEY");
        review.put("requestEvidenceSha256",
            proposal.get("requestEvidenceSha256").asText());
        assertEquals(400, m3d4b2Post(reviewUrl + "/reviews",
            admin, review.toString()).statusCode());
        review.put("disposition", "REJECTED");
        assertTrue(List.of(401, 403).contains(
            m3d4b2Post(reviewUrl + "/reviews",
                authorization, review.toString()).statusCode()));
        assertTrue(List.of(401, 403).contains(
            m3d4b2Post(reviewUrl + "/reviews",
                null, review.toString()).statusCode()));
        assertEquals(404, m3d4b2Post(
            "http://127.0.0.1:" + port + "/api/projects/" + UUID.randomUUID() +
            "/typed-key-enrollment-requests/" + proposal.get("requestId").asText() +
            "/reviews", admin, review.toString()).statusCode());
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_enrollment_reviews
            WHERE request_id = ?
            """, Integer.class, UUID.fromString(
                proposal.get("requestId").asText())));
    }

    private String m3d4c2b2b1WitnessToken() {
        m3d4b2bFinalSignerToken();
        String username = "m3d4c2b2b1_independent_ceremony_witness";
        String email = "independent-ceremony-witness@example.test";
        UUID owner = ensureFixtureOwner();
        List<UUID> existing = jdbcTemplate.query("""
                SELECT id FROM users WHERE username = ?
                """, (rs, n) -> rs.getObject("id", UUID.class), username);
        UUID id = existing.isEmpty() ? UUID.randomUUID() : existing.get(0);
        if (existing.isEmpty()) {
            jdbcTemplate.update("""
                    INSERT INTO users
                    (id, username, email, password_hash, first_name, last_name,
                     is_active, is_verified, failed_login_attempts,
                     created_at, updated_at)
                    VALUES (?, ?, ?, ?, 'Offline', 'Witness', TRUE, TRUE, 0,
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, id, username, email,
                    passwordEncoder.encode("synthetic-witness-only"));
        } else {
            jdbcTemplate.update("""
                    UPDATE users SET email = ?, is_active = TRUE,
                        is_verified = TRUE, updated_at = CURRENT_TIMESTAMP
                    WHERE id = ?
                    """, email, id);
        }
        UUID login = jdbcTemplate.queryForObject("""
                SELECT id FROM roles WHERE name = 'M3D4B1_TEST_LOGIN_ROLE'
                """, UUID.class);
        UUID admin = jdbcTemplate.queryForObject("""
                SELECT id FROM roles WHERE name = 'PROJECT_ADMIN'
                """, UUID.class);
        int count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM user_roles
                WHERE user_id = ? AND role_id = ? AND project_id IS NULL
                """, Integer.class, id, login);
        if (count == 0) {
            jdbcTemplate.update("""
                    INSERT INTO user_roles (id, user_id, role_id, assigned_by)
                    VALUES (?, ?, ?, ?)
                    """, UUID.randomUUID(), id, login, owner);
        }
        List<UUID> memberships = jdbcTemplate.query("""
                SELECT id FROM project_members
                WHERE project_id = ? AND user_id = ? AND role_id = ?
                """, (rs, n) -> rs.getObject("id", UUID.class),
                TEST_PROJECT_ID, id, admin);
        if (memberships.isEmpty()) {
            jdbcTemplate.update("""
                    INSERT INTO project_members
                    (id, project_id, user_id, role_id, assigned_by,
                     is_active, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, TRUE,
                        CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """, UUID.randomUUID(), TEST_PROJECT_ID, id, admin, owner);
        } else {
            jdbcTemplate.update("""
                    UPDATE project_members SET is_active = TRUE,
                        updated_at = CURRENT_TIMESTAMP WHERE id = ?
                    """, memberships.get(0));
        }
        return "Bearer " + jwtService.generateToken(
                userDetailsService.loadUserByUsername(username));
    }

    private record M3D4C2B2B1Fixture(
            String id, String keyId, String proposerToken,
            String reviewerToken, String witnessToken,
            String proposalHash, String reviewHash, String keyHash) {}

    private M3D4C2B2B1Fixture m3d4c2b2b1ReviewedProposal() throws Exception {
        return m3d4c2b2b1ReviewedProposal(null);
    }

    private M3D4C2B2B1Fixture m3d4c2b2b1ReviewedProposal(java.security.KeyPair syntheticKey) throws Exception {
        return m3d4c2b2b1ReviewedProposal(syntheticKey,TEST_PROJECT_ID,"ROTATION_REVIEW");
    }

    private M3D4C2B2B1Fixture m3d4c2b2b1ReviewedProposal(java.security.KeyPair syntheticKey,
            UUID project, String purpose) throws Exception {
        String proposer = m3d4bReviewerToken();
        String reviewer = m3d4b2bFinalSignerToken();
        String witness = m3d4c2b2b1WitnessToken();
        String keyId = "ceremony-untrusted-" + UUID.randomUUID();
        var proposalBody = m3d4c2b2aProposal(keyId, "p-" + UUID.randomUUID());
        proposalBody.put("purpose",purpose);
        String enrollmentUrl = m3d4c2b2aKeyReviewUrl().replace(TEST_PROJECT_ID.toString(),project.toString());
        if (syntheticKey != null) proposalBody.put("publicKeySpkiBase64Url",
                Base64.getUrlEncoder().withoutPadding().encodeToString(syntheticKey.getPublic().getEncoded()));
        var proposed = m3d4b2Post(enrollmentUrl, proposer, proposalBody.toString());
        assertEquals(201, proposed.statusCode(), proposed.body());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var json = mapper.readTree(proposed.body());
        String id = json.get("requestId").asText();
        String proposalHash = json.get("requestEvidenceSha256").asText();
        var payload = mapper.createObjectNode();
        payload.put("disposition", "REQUIRES_OFFLINE_KEY_CEREMONY");
        payload.put("requestEvidenceSha256", proposalHash);
        var reviewed = m3d4b2Post(
            enrollmentUrl + "/" + id + "/reviews",
            reviewer, payload.toString());
        assertEquals(201, reviewed.statusCode(), reviewed.body());
        var review = mapper.readTree(reviewed.body());
        return new M3D4C2B2B1Fixture(
            id, keyId, proposer, reviewer, witness, proposalHash,
            review.get("reviewEvidenceSha256").asText(),
            json.get("publicKeySha256").asText());
    }

    private String m3d4c2b2b1CeremonyUrl(String requestId) {
        return "http://127.0.0.1:" + port + "/api/projects/" +
            TEST_PROJECT_ID + "/typed-key-ceremony-commitments/" + requestId;
    }

    private com.fasterxml.jackson.databind.node.ObjectNode m3d4c2b2b1Body(
            M3D4C2B2B1Fixture f) {
        var request = new com.fasterxml.jackson.databind.ObjectMapper()
                .createObjectNode();
        request.put("clientRequestId", "witness-" + UUID.randomUUID());
        request.put("proposalEvidenceSha256", f.proposalHash());
        request.put("reviewEvidenceSha256", f.reviewHash());
        request.put("observedKeySha256", f.keyHash());
        request.put("externalBundleSha256", "e".repeat(64));
        request.put("externalReference", "offline-evidence-only-" + f.id());
        return request;
    }

    @Test
    void m3d4c2b2b1ThirdWitnessCommitsAuditableHashButCannotActivateKey()
            throws Exception {
        var f = m3d4c2b2b1ReviewedProposal();
        String url = m3d4c2b2b1CeremonyUrl(f.id());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var context = m3d4bReviewerGet(url + "/context", f.witnessToken());
        assertEquals(200, context.statusCode(), context.body());
        var ctx = mapper.readTree(context.body());
        assertEquals("THIRD_PERSON_EVIDENCE_COMMITMENT_ONLY",
            ctx.get("state").asText());
        assertEquals(f.proposalHash(),
            ctx.get("proposalEvidenceSha256").asText());
        assertEquals(f.reviewHash(),
            ctx.get("reviewEvidenceSha256").asText());
        assertEquals(f.keyHash(),
            ctx.get("proposedKeySha256").asText());
        assertFalse(ctx.get("trustedKeyRegistered").asBoolean());
        assertFalse(ctx.get("canIssueGrant").asBoolean());
        assertNotEquals(ctx.get("proposerId").asText(),
            ctx.get("reviewerId").asText());
        assertNotEquals(ctx.get("proposerId").asText(),
            ctx.get("witnessId").asText());
        assertNotEquals(ctx.get("reviewerId").asText(),
            ctx.get("witnessId").asText());

        var body = m3d4c2b2b1Body(f);
        var recorded = m3d4b2Post(url, f.witnessToken(), body.toString());
        assertEquals(201, recorded.statusCode(), recorded.body());
        var packet = mapper.readTree(recorded.body());
        assertEquals("EVIDENCE_COMMITTED_PENDING_EXTERNAL_ATTESTATION_NO_TRUST",
            packet.get("state").asText());
        assertTrue(packet.get("commitmentSha256").asText().matches("[0-9a-f]{64}"));
        assertFalse(packet.get("independentlyAttested").asBoolean());
        assertFalse(packet.get("trustedKeyRegistered").asBoolean());
        assertFalse(packet.get("canIssueGrant").asBoolean());
        assertFalse(packet.get("canTransfer").asBoolean());
        assertFalse(packet.get("canSubmit").asBoolean());
        assertFalse(recorded.body().contains("public_key_spki"));
        assertFalse(recorded.body().contains("privateKey"));
        assertEquals(200, m3d4bReviewerGet(
            url + "/evidence-packet", f.witnessToken()).statusCode());

        var replay = m3d4b2Post(url, f.witnessToken(), body.toString());
        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals(packet.get("recordedAt").asText(),
            mapper.readTree(replay.body()).get("recordedAt").asText());
        var changed = body.deepCopy();
        changed.put("externalBundleSha256", "f".repeat(64));
        assertEquals(409, m3d4b2Post(
            url, f.witnessToken(), changed.toString()).statusCode());
        assertEquals(1, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_ceremony_commitments
            WHERE request_id = ?
            """, Integer.class, UUID.fromString(f.id())));
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id = ?
            """, Integer.class, f.keyId()));
    }

    @Test
    void custodyPossessionConsumesOneDurableNonceWithoutActivatingTrust() throws Exception {
        exerciseCustodyActivation(TEST_PROJECT_ID,"ROTATION_REVIEW");
    }

    @Test
    void custodyInitialAndCompromiseActivationAreRollbackOnly() throws Exception {
        // Isolate these cases from other tests' synthetic trust keys.
        m3d4bReviewerToken();
        m3d4b2bFinalSignerToken();
        m3d4c2b2b1WitnessToken();
        for (String purpose : List.of("NEW_PROJECT_PILOT","COMPROMISE_REPLACEMENT")) {
            UUID project = UUID.randomUUID();
            UUID owner = ensureFixtureOwner();
            jdbcTemplate.update("""
                    INSERT INTO projects(id,name,is_active,owner_id,created_by_id,updated_by_id)
                    VALUES (?,'Synthetic custody isolation',TRUE,?,?,?)
                    """,project,owner,owner,owner);
            var members = jdbcTemplate.query("""
                    SELECT DISTINCT m.user_id,m.role_id FROM project_members m
                    JOIN roles r ON r.id=m.role_id
                    WHERE m.project_id=? AND m.is_active=TRUE AND r.project_id IS NULL
                      AND r.name IN ('PROJECT_MANAGER','PROJECT_ADMIN')
                    """,(rs,n)->List.of(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)),TEST_PROJECT_ID);
            for (var member : members)
                jdbcTemplate.update("""
                        INSERT INTO project_members(id,project_id,user_id,role_id,assigned_by,is_active)
                        VALUES (?,?,?,?,?,TRUE)
                        """,UUID.randomUUID(),project,member.get(0),member.get(1),owner);
            exerciseCustodyActivation(project,purpose);
        }
    }

    private void exerciseCustodyActivation(UUID project, String purpose) throws Exception {
        var key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var f = m3d4c2b2b1ReviewedProposal(key,project,purpose);
        var response = m3d4b2Post(m3d4c2b2b1CeremonyUrl(f.id()).replace(
                TEST_PROJECT_ID.toString(),project.toString()), f.witnessToken(),
                m3d4c2b2b1Body(f).toString());
        assertEquals(201, response.statusCode(), response.body());
        var packet = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.body());
        var ceremony = new org.odk.platform.service.ExplicitMappingCustodyPreflight.Ceremony(
                project, UUID.fromString(f.id()), f.keyId(), f.keyHash(),
                packet.get("commitmentSha256").asText(), "e".repeat(64));
        var substituted = new org.odk.platform.service.ExplicitMappingCustodyPreflight.Ceremony(
                project, UUID.fromString(f.id()), f.keyId(), f.keyHash(),
                packet.get("commitmentSha256").asText(), "f".repeat(64));
        assertThrows(IllegalStateException.class, () -> custodyPossession.issue(substituted));
        var challenge = custodyPossession.issue(ceremony);
        assertThrows(IllegalStateException.class, () -> custodyPossession.issue(ceremony));
        var signer = java.security.Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(org.odk.platform.service.ExplicitMappingCustodyPreflight.canonicalBytes(challenge));
        String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        var changed = new org.odk.platform.service.ExplicitMappingCustodyPreflight.Challenge(
                ceremony, "1".repeat(64), challenge.issuedAt(), challenge.expiresAt());
        assertThrows(IllegalStateException.class, () -> custodyPossession.record(changed, signature));
        assertThrows(IllegalStateException.class, () -> custodyPossession.record(challenge, signature + "="));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_custody_possessions WHERE request_id=?",
                Integer.class, ceremony.requestId()));
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Boolean> consume = () -> {
                try {
                    var evidence = custodyPossession.record(challenge, signature);
                    assertTrue(evidence.proofOfPossession());
                    assertFalse(evidence.trustedKeyRegistered());
                    assertFalse(evidence.independentlyAttested());
                    assertFalse(evidence.canIssueGrant());
                    assertFalse(evidence.canSubmit());
                    return true;
                } catch (IllegalStateException rejected) {
                    return false;
                }
            };
            var first = pool.submit(consume);
            var second = pool.submit(consume);
            assertNotEquals(first.get(20, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(20, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS));
        }
        assertThrows(IllegalStateException.class, () -> custodyPossession.record(challenge, signature));
        assertThrows(IllegalStateException.class, () -> custodyPossession.issue(ceremony));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_custody_possessions WHERE request_id=? AND nonce=?",
                Integer.class, ceremony.requestId(), challenge.nonce()));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id=?",
                Integer.class, f.keyId()));
        // Independent verifier key and policy come from a synthetic trust
        // configuration, not from the enrollment proposal or signed statement.
        var verifier = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] verifierSpki = verifier.getPublic().getEncoded();
        String verifierPin = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(verifierSpki));
        String challengeHash = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                .getInstance("SHA-256").digest(org.odk.platform.service.ExplicitMappingCustodyPreflight
                        .canonicalBytes(challenge)));
        String possessionHash = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                .getInstance("SHA-256").digest(Base64.getUrlDecoder().decode(signature)));
        var attestationScope = new org.odk.platform.service.ExplicitMappingCustodyAttestation.Scope(
                ceremony, challenge.nonce(), challengeHash, possessionHash);
        long attested = java.time.Instant.now().getEpochSecond();
        String provider = "synthetic-hsm";
        String policy = "a".repeat(64);
        var statement = new org.odk.platform.service.ExplicitMappingCustodyAttestation.Statement(
                attestationScope, provider, policy, "b".repeat(64), verifierPin, attested, attested+120);
        var attestor = java.security.Signature.getInstance("Ed25519");
        attestor.initSign(verifier.getPrivate());
        attestor.update(org.odk.platform.service.ExplicitMappingCustodyAttestation.canonicalBytes(statement));
        String signedAttestation = Base64.getUrlEncoder().withoutPadding().encodeToString(attestor.sign());
        for (long invalidNow : new long[]{attested-1, attested+120}) {
            assertFalse(org.odk.platform.service.ExplicitMappingCustodyAttestation.verify(
                    attestationScope, statement, signedAttestation, verifierSpki, verifierPin,
                    provider, policy, java.time.Instant.ofEpochSecond(invalidNow), attested)
                    .verifiedAttestationSignature());
        }
        assertFalse(org.odk.platform.service.ExplicitMappingCustodyAttestation.verify(
                attestationScope, statement, signedAttestation, verifierSpki, verifierPin,
                provider, policy, java.time.Instant.ofEpochSecond(attested), attested+1)
                .verifiedAttestationSignature());
        assertThrows(IllegalStateException.class, () -> custodyPossession.recordAttestation(
                statement, signedAttestation, verifierSpki, verifierPin, "wrong-provider", policy));
        assertThrows(IllegalStateException.class, () -> custodyPossession.recordAttestation(
                statement, signedAttestation, verifierSpki, verifierPin, provider, "c".repeat(64)));
        assertThrows(IllegalStateException.class, () -> custodyPossession.recordAttestation(
                statement, signedAttestation, key.getPublic().getEncoded(), f.keyHash(), provider, policy));
        var mismatched = new org.odk.platform.service.ExplicitMappingCustodyAttestation.Statement(
                attestationScope, provider, policy, "d".repeat(64), verifierPin, attested, attested+120);
        assertThrows(IllegalStateException.class, () -> custodyPossession.recordAttestation(
                mismatched, signedAttestation, verifierSpki, verifierPin, provider, policy));
        assertThrows(IllegalStateException.class, () -> custodyPossession.recordAttestation(
                statement, signedAttestation + "=", verifierSpki, verifierPin, provider, policy));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_custody_attestations WHERE request_id=?",
                Integer.class, ceremony.requestId()));
        var attestation = custodyPossession.recordAttestation(
                statement, signedAttestation, verifierSpki, verifierPin, provider, policy);
        assertTrue(attestation.verifiedAttestationSignature());
        assertFalse(attestation.trustedKeyRegistered());
        assertFalse(attestation.canIssueGrant());
        assertFalse(attestation.canTransfer());
        assertFalse(attestation.canSubmit());
        assertThrows(IllegalStateException.class, () -> custodyPossession.recordAttestation(
                statement, signedAttestation, verifierSpki, verifierPin, provider, policy));
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_custody_attestations WHERE request_id=?",
                Integer.class, ceremony.requestId()));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id=?",
                Integer.class, f.keyId()));
        // Disposable predecessor fixture. The rehearsal must perform the
        // replacement and revocation in one rollback-only transaction.
        UUID witnessId = jdbcTemplate.queryForObject("""
                SELECT witness_user_id FROM typed_mapping_key_ceremony_commitments WHERE request_id=?
                """, UUID.class, ceremony.requestId());
        if ("NEW_PROJECT_PILOT".equals(purpose)) {
            var initial = withWebAuthentication(f.witnessToken(), () ->
                    activationRehearsal.rehearseInitial(statement,signedAttestation,verifierSpki,
                            verifierPin,provider,policy,witnessId));
            assertEquals("INITIAL_ACTIVATION_REHEARSED_ROLLBACK_ONLY",initial.state());
            assertFalse(initial.trustedKeyRegistered());
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE project_id=?",Integer.class,project));
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_key_activation_audit WHERE request_id=?",
                    Integer.class,ceremony.requestId()));
        }
        String predecessor = "synthetic-rotation-" + UUID.randomUUID();
        var oldKey = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] oldSpki = oldKey.getPublic().getEncoded();
        String predecessorPin = java.util.HexFormat.of().formatHex(java.security.MessageDigest
                .getInstance("SHA-256").digest(oldSpki));
        var rotationNow = java.time.Instant.now();
        jdbcTemplate.update("""
                INSERT INTO typed_mapping_trust_keys
                (key_id,project_id,public_key_spki,valid_from,valid_until,registered_by)
                VALUES (?,?,?,?,?,?)
                """,predecessor,project,oldSpki,
                java.sql.Timestamp.from(rotationNow.minusSeconds(60)),
                java.sql.Timestamp.from(rotationNow.plusSeconds(600)),witnessId);
        if ("NEW_PROJECT_PILOT".equals(purpose)) {
            assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.witnessToken(), () ->
                    activationRehearsal.rehearseInitial(statement,signedAttestation,verifierSpki,
                            verifierPin,provider,policy,witnessId)));
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_key_activation_audit WHERE request_id=?",
                    Integer.class,ceremony.requestId()));
            return;
        }
        if ("COMPROMISE_REPLACEMENT".equals(purpose)) {
            java.util.function.Supplier<org.odk.platform.service.ExplicitMappingTrustActivationRehearsal.Evidence>
                    replacement = () -> activationRehearsal.rehearseCompromiseReplacement(
                        statement,signedAttestation,verifierSpki,verifierPin,provider,policy,
                        witnessId,predecessor,predecessorPin);
            assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.witnessToken(),replacement));
            jdbcTemplate.update("""
                    INSERT INTO typed_mapping_key_revocations(key_id,revoked_by,reason)
                    VALUES (?,?,'KEY_COMPROMISE')
                    """,predecessor,witnessId);
            var replaced = withWebAuthentication(f.witnessToken(),replacement);
            assertEquals("COMPROMISE_REPLACEMENT_REHEARSED_ROLLBACK_ONLY",replaced.state());
            assertFalse(replaced.trustedKeyRegistered());
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id=?",Integer.class,f.keyId()));
            assertEquals("KEY_COMPROMISE",jdbcTemplate.queryForObject(
                    "SELECT reason FROM typed_mapping_key_revocations WHERE key_id=?",String.class,predecessor));
            assertEquals(0,jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM typed_mapping_key_activation_audit WHERE request_id=?",
                    Integer.class,ceremony.requestId()));
            return;
        }
        java.util.function.Supplier<org.odk.platform.service.ExplicitMappingTrustActivationRehearsal.Evidence>
                rotation = () -> activationRehearsal.rehearseRotation(statement,signedAttestation,
                    verifierSpki,verifierPin,provider,policy,witnessId,predecessor,predecessorPin);
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.reviewerToken(),rotation));
        assertThrows(IllegalStateException.class, () -> withMobileAuthentication(authorization,rotation));
        assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.witnessToken(), () ->
                activationRehearsal.rehearseRotation(statement,signedAttestation,verifierSpki,verifierPin,
                    provider,policy,witnessId,predecessor,"0".repeat(64))));
        var rehearsed = withWebAuthentication(f.witnessToken(),rotation);
        assertEquals("ROTATION_TRANSACTION_REHEARSED_ROLLBACK_ONLY",rehearsed.state());
        assertFalse(rehearsed.trustedKeyRegistered());
        assertFalse(rehearsed.canIssueGrant());
        assertFalse(rehearsed.canSubmit());
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id=?",Integer.class,f.keyId()));
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_key_revocations WHERE key_id=?",Integer.class,predecessor));
        assertEquals(1,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id=?",Integer.class,predecessor));
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_key_activation_audit WHERE request_id=?",
                Integer.class,ceremony.requestId()));
        // Stale membership must fail even when the attestation remains valid.
        jdbcTemplate.update("UPDATE project_members SET is_active=FALSE WHERE project_id=? AND user_id=?",
                project,witnessId);
        try {
            assertThrows(IllegalStateException.class, () -> withWebAuthentication(f.witnessToken(),rotation));
        } finally {
            jdbcTemplate.update("UPDATE project_members SET is_active=TRUE WHERE project_id=? AND user_id=?",
                    project,witnessId);
        }
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id=?",Integer.class,f.keyId()));
        assertEquals(0,jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM typed_mapping_key_revocations WHERE key_id=?",Integer.class,predecessor));
    }

    @Test
    void m3d4c2b2b1SelfWitnessAndStaleEvidenceAreDenied() throws Exception {
        var f = m3d4c2b2b1ReviewedProposal();
        String url = m3d4c2b2b1CeremonyUrl(f.id());
        var body = m3d4c2b2b1Body(f);
        assertEquals(409, m3d4bReviewerGet(
            url + "/context", f.reviewerToken()).statusCode());
        assertEquals(409, m3d4b2Post(
            url, f.reviewerToken(), body.toString()).statusCode());
        assertEquals(404, m3d4bReviewerGet(
            url + "/context", f.proposerToken()).statusCode());
        var tampered = body.deepCopy();
        tampered.put("observedKeySha256", "f".repeat(64));
        assertEquals(409, m3d4b2Post(
            url, f.witnessToken(), tampered.toString()).statusCode());
        tampered = body.deepCopy();
        tampered.put("reviewEvidenceSha256", "f".repeat(64));
        assertEquals(409, m3d4b2Post(
            url, f.witnessToken(), tampered.toString()).statusCode());

        UUID id = UUID.fromString(f.id());
        try {
            jdbcTemplate.update("""
                UPDATE typed_mapping_key_enrollment_reviews
                SET disposition = 'REJECTED' WHERE request_id = ?
                """, id);
            assertEquals(409, m3d4bReviewerGet(
                url + "/context", f.witnessToken()).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE typed_mapping_key_enrollment_reviews
                SET disposition = 'REQUIRES_OFFLINE_KEY_CEREMONY'
                WHERE request_id = ?
                """, id);
        }
        assertEquals(200, m3d4bReviewerGet(
            url + "/context", f.witnessToken()).statusCode());

        UUID proposer = jdbcTemplate.queryForObject("""
            SELECT requester_user_id FROM typed_mapping_key_enrollment_requests
            WHERE id = ?
            """, UUID.class, id);
        try {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = FALSE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, proposer);
            assertEquals(409, m3d4b2Post(
                url, f.witnessToken(), body.toString()).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE project_members SET is_active = TRUE
                WHERE project_id = ? AND user_id = ?
                """, TEST_PROJECT_ID, proposer);
        }
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_key_ceremony_commitments
            WHERE request_id = ?
            """, Integer.class, id));
    }

    @Test
    void m3d4c2b2b1WitnessAuthorizationAndCommittedHashTamperingFailClosed()
            throws Exception {
        var f = m3d4c2b2b1ReviewedProposal();
        String url = m3d4c2b2b1CeremonyUrl(f.id());
        var body = m3d4c2b2b1Body(f);
        var anonymous = m3d4b2Post(url, null, body.toString());
        assertTrue(anonymous.statusCode() == 401 ||
                   anonymous.statusCode() == 403);
        var mobile = m3d4b2Post(url, authorization, body.toString());
        assertTrue(mobile.statusCode() == 401 ||
                   mobile.statusCode() == 403);
        assertEquals(404, m3d4b2Post(
            "http://127.0.0.1:" + port + "/api/projects/" + UUID.randomUUID() +
            "/typed-key-ceremony-commitments/" + f.id(),
            f.witnessToken(), body.toString()).statusCode());
        var recorded = m3d4b2Post(url, f.witnessToken(), body.toString());
        assertEquals(201, recorded.statusCode(), recorded.body());
        UUID requestId = UUID.fromString(f.id());
        try {
            jdbcTemplate.update("""
                UPDATE typed_mapping_key_ceremony_commitments
                SET external_bundle_sha256 = ? WHERE request_id = ?
                """, "f".repeat(64), requestId);
            assertEquals(409, m3d4bReviewerGet(
                url + "/evidence-packet", f.witnessToken()).statusCode());
        } finally {
            jdbcTemplate.update("""
                UPDATE typed_mapping_key_ceremony_commitments
                SET external_bundle_sha256 = ? WHERE request_id = ?
                """, "e".repeat(64), requestId);
        }
        assertEquals(200, m3d4bReviewerGet(
            url + "/evidence-packet", f.witnessToken()).statusCode());
        assertEquals(0, jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM typed_mapping_trust_keys WHERE key_id = ?
            """, Integer.class, f.keyId()));
    }

}
