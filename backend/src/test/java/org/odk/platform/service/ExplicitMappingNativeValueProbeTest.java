package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitMappingNativeValueProbeTest {
    private static String form(String root, String field, String version) {
        return """
                <h:html xmlns:h="http://www.w3.org/1999/xhtml" xmlns="http://www.w3.org/2002/xforms">
                  <h:head><h:title>Native projection fixture</h:title><model>
                    <instance><%s id="fixture" version="%s"><%s/></%s></instance>
                    <bind nodeset="/%s/%s" type="string"/>
                  </model></h:head>
                  <h:body><input ref="/%s/%s"><label>Answer</label></input></h:body>
                </h:html>
                """.formatted(root, version, field, root, root, field, root, field);
    }

    private static String hash(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void renamedNativeTextIsAcceptedButChangedFormsAndAnswersAreRejected() throws Exception {
        String source = form("data", "former", "1");
        String target = form("data", "renamed", "2");
        String xml = "<data><former> synthetic answer </former></data>";
        var manifest = new ExplicitMappingManifest(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), hash(source), hash(target),
                List.of(new ExplicitMappingManifest.FieldRule("/data/former", "/data/renamed",
                        ExplicitMappingManifest.ScalarType.TEXT)));
        Instant now = Instant.ofEpochSecond(1790000000);
        var grant = new SignedMappingGrantVerifier.Grant(UUID.randomUUID(), UUID.randomUUID(),
                manifest.workId(), UUID.randomUUID(), manifest.sourceSubmissionId(),
                manifest.targetFormVersionId(), UUID.randomUUID(), UUID.randomUUID(),
                "uuid:" + UUID.randomUUID(), hash(xml), hash(source), hash(target),
                "c".repeat(64), "synthetic-key", now, now, now.plusSeconds(60),
                List.of(new SignedMappingGrantVerifier.FieldRule("/data/renamed",
                        SignedMappingGrantVerifier.NativeType.TEXT)));
        var scope = new ExplicitMappingAuthorizationEnvelope.Scope(grant, manifest, UUID.randomUUID(),
                "d".repeat(64), "e".repeat(64), now.plusSeconds(120));
        var loader = new JavaRosaFormLoader();
        assertEquals("NATIVE_EXPLICIT_CANDIDATE_ONLY",
                NativeTypedMappingSchemaProbe.inspectExplicit(source, target, manifest, loader).get(0).state());
        assertTrue(ExplicitMappingNativeValueProbe.accepts(source, target, xml, scope, loader));
        assertFalse(ExplicitMappingNativeValueProbe.accepts(source, target + " ", xml, scope, loader));
        assertFalse(ExplicitMappingNativeValueProbe.accepts(source, target, xml + " ", scope, loader));
        assertFalse(ExplicitMappingNativeValueProbe.accepts(source, target, null, scope, loader));

        // Synthetic receipt and signature test framing only; neither confers authority.
        var binding = new ExplicitMappingConsentBoundEnvelope.ConsentBinding(
                "8".repeat(64), "7".repeat(64), "synthetic-verifier",
                now.minusSeconds(10), now.plusSeconds(90));
        var envelope = new ExplicitMappingConsentBoundEnvelope.Envelope(
                new ExplicitMappingConsentBoundEnvelope.Scope(scope, binding),
                java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]));
        var receipt = new ExplicitMappingConsumptionService.Receipt(UUID.randomUUID(),
                grant.grantId(), grant.recommendationId(), UUID.randomUUID());
        var candidate = ExplicitMappingRestrictedDeliveryCandidate.prepare(
                envelope, receipt, source, target, xml, loader);
        assertEquals(java.util.Map.of("/data/renamed", " synthetic answer "), candidate.answers());
        assertFalse(candidate.canTransfer());
        assertFalse(candidate.canSubmit());
        assertEquals("RestrictedDeliveryCandidate[redacted]", candidate.toString());
        assertThrows(UnsupportedOperationException.class,
                () -> candidate.answers().put("/data/extra", "unexpected"));
        assertEquals(candidate.commitmentSha256(),
                ExplicitMappingRestrictedDeliveryCandidate.prepare(
                        envelope, receipt, source, target, xml, loader).commitmentSha256());
        var changedRequest = new ExplicitMappingConsumptionService.Receipt(receipt.receiptId(),
                receipt.grantId(), receipt.recommendationId(), UUID.randomUUID());
        assertNotEquals(candidate.commitmentSha256(),
                ExplicitMappingRestrictedDeliveryCandidate.prepare(
                        envelope, changedRequest, source, target, xml, loader).commitmentSha256());
        var wrongGrant = new ExplicitMappingConsumptionService.Receipt(receipt.receiptId(),
                UUID.randomUUID(), receipt.recommendationId(), receipt.requestId());
        assertThrows(IllegalArgumentException.class,
                () -> ExplicitMappingRestrictedDeliveryCandidate.prepare(
                        envelope, wrongGrant, source, target, xml, loader));
        assertThrows(IllegalArgumentException.class,
                () -> ExplicitMappingRestrictedDeliveryCandidate.prepare(
                        envelope, receipt, source, target, xml + " ", loader));
    }

    @Test void finalNativeValuesMustRemainExactAfterLaterMutations() {
        var nativeForm = FormDefinition.createNew(form("data","renamed","2"), UUID.randomUUID().toString());
        nativeForm.setValue("/data/renamed", new org.javarosa.core.model.data.StringData("original"));
        var expected = java.util.Map.<String,Object>of("/data/renamed","original");
        assertTrue(ExplicitMappingNativeValueProbe.retainsNativeValues(nativeForm,expected));
        nativeForm.setValue("/data/renamed", new org.javarosa.core.model.data.StringData("changed"));
        assertFalse(ExplicitMappingNativeValueProbe.retainsNativeValues(nativeForm,expected));
        assertFalse(ExplicitMappingNativeValueProbe.retainsNativeValues(nativeForm,
                java.util.Map.of("/data/missing","changed")));
        assertFalse(ExplicitMappingNativeValueProbe.retainsNativeValues(nativeForm,
                java.util.Map.of("/wrong/renamed","changed")));
        assertFalse(ExplicitMappingNativeValueProbe.retainsNativeValues(nativeForm,java.util.Map.of()));
    }

    @Test void amendmentPackageAcceptsUnboundMetadataAndRejectsAlteredContent() throws Exception {
        String source = form("data", "former", "1");
        String baseTarget = form("data", "renamed", "2")
                .replace("<renamed/>", "<renamed/><defaulted>target default</defaulted>"
                        + "<meta><instanceID/><deprecatedID/></meta>");
        String oldId = "uuid:" + UUID.randomUUID();
        String newId = "uuid:" + UUID.randomUUID();
        String sourceXml = "<data><former>original</former></data>";
        Instant now = Instant.ofEpochSecond(1790000000);
        for (String target : List.of(baseTarget, baseTarget.replace("</model>",
                "<bind nodeset=\"/data/meta/instanceID\" type=\"string\"/>"
                + "<bind nodeset=\"/data/meta/deprecatedID\" type=\"string\"/></model>"))) {
            var manifest = new ExplicitMappingManifest(UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), hash(source), hash(target),
                    List.of(new ExplicitMappingManifest.FieldRule("/data/former", "/data/renamed",
                            ExplicitMappingManifest.ScalarType.TEXT)));
            var grant = new SignedMappingGrantVerifier.Grant(UUID.randomUUID(), UUID.randomUUID(),
                    manifest.workId(), UUID.randomUUID(), manifest.sourceSubmissionId(),
                    manifest.targetFormVersionId(), UUID.randomUUID(), UUID.randomUUID(),
                    oldId, hash(sourceXml), hash(source), hash(target), "c".repeat(64),
                    "synthetic-key", now, now, now.plusSeconds(60),
                    List.of(new SignedMappingGrantVerifier.FieldRule("/data/renamed",
                            SignedMappingGrantVerifier.NativeType.TEXT)));
            var scope = new ExplicitMappingAuthorizationEnvelope.Scope(grant, manifest, UUID.randomUUID(),
                    "d".repeat(64), "e".repeat(64), now.plusSeconds(120));
            String xml = "<data id=\"fixture\" version=\"2\"><renamed>edited &amp; retained</renamed>"
                    + "<defaulted>target default</defaulted><meta><instanceID>" + newId
                    + "</instanceID><deprecatedID>" + oldId + "</deprecatedID></meta></data>";
            assertTrue(ExplicitMappingAmendmentPackageProbe.accepts(target, xml, scope, newId));
            assertFalse(ExplicitMappingAmendmentPackageProbe.accepts(target,
                    xml.replace(oldId, newId), scope, newId));
            assertFalse(ExplicitMappingAmendmentPackageProbe.accepts(target,
                    xml.replace("target default", "changed"), scope, newId));
            assertFalse(ExplicitMappingAmendmentPackageProbe.accepts(target,
                    xml.replace("</renamed>", "</renamed><renamed>duplicate</renamed>"), scope, newId));
            assertFalse(ExplicitMappingAmendmentPackageProbe.accepts(target,
                    xml.replace("version=\"2\"", "version=\"1\""), scope, newId));
        }
    }
}
