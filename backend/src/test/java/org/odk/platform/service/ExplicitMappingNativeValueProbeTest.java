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
    }
}
