package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitMappingScalarProjectionTest {
    private static ExplicitMappingAuthorizationEnvelope.Scope scope(String xml,
            List<ExplicitMappingManifest.FieldRule> rules) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(xml.getBytes(StandardCharsets.UTF_8)));
        var manifest = new ExplicitMappingManifest(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), "a".repeat(64), "b".repeat(64), rules);
        Instant now = Instant.ofEpochSecond(1790000000);
        var grant = new SignedMappingGrantVerifier.Grant(UUID.randomUUID(), UUID.randomUUID(),
                manifest.workId(), UUID.randomUUID(), manifest.sourceSubmissionId(),
                manifest.targetFormVersionId(), UUID.randomUUID(), UUID.randomUUID(),
                "uuid:" + UUID.randomUUID(), hash, manifest.sourceXFormSha256(),
                manifest.targetXFormSha256(), "c".repeat(64), "synthetic-key", now, now,
                now.plusSeconds(60), manifest.rules().stream().map(r ->
                    new SignedMappingGrantVerifier.FieldRule(r.targetPath(),
                        SignedMappingGrantVerifier.NativeType.valueOf(r.type().name()))).toList());
        return new ExplicitMappingAuthorizationEnvelope.Scope(grant, manifest, UUID.randomUUID(),
                "d".repeat(64), "e".repeat(64), now.plusSeconds(120));
    }

    private static ExplicitMappingManifest.FieldRule rule(String source, String target,
            ExplicitMappingManifest.ScalarType type) {
        return new ExplicitMappingManifest.FieldRule(source, target, type);
    }

    @Test void projectsOnlyExplicitScalarsWithoutCoercionOrMetadata() throws Exception {
        String xml = "<data><secret>not mapped</secret><name>A &amp; B</name><group><age>42</age>"
                + "<amount>12.50</amount><date>2024-02-29</date></group><meta><instanceID>hidden</instanceID></meta></data>";
        var rules = List.of(rule("/data/name", "/new/renamed", ExplicitMappingManifest.ScalarType.TEXT),
                rule("/data/group/age", "/new/age", ExplicitMappingManifest.ScalarType.INTEGER),
                rule("/data/group/amount", "/new/amount", ExplicitMappingManifest.ScalarType.DECIMAL),
                rule("/data/group/date", "/new/date", ExplicitMappingManifest.ScalarType.DATE));
        var result = ExplicitMappingScalarProjection.project(xml, scope(xml, rules));
        assertEquals(Map.of("/new/renamed", "A & B", "/new/age", "42",
                "/new/amount", "12.50", "/new/date", "2024-02-29"), result);
        assertThrows(UnsupportedOperationException.class, () -> result.put("/new/other", "bad"));
        assertThrows(IllegalArgumentException.class, () ->
                ExplicitMappingScalarProjection.project(xml + " ", scope(xml, rules)));
    }

    @Test void rejectsAmbiguousMissingStructuredAndUnsafeXmlEvenWithMatchingHash() throws Exception {
        var rules = List.of(rule("/data/name", "/new/name", ExplicitMappingManifest.ScalarType.TEXT));
        for (String xml : List.of("<data/>", "<data><name>one</name><name>two</name></data>",
                "<data><name><child>hidden</child></name></data>",
                "<data><name flag='true'>value</name></data>",
                "<data><name xmlns='urn:foreign'>value</name></data>",
                "<data><name>valid</name>" + "<nested>".repeat(101) + "</nested>".repeat(101) + "</data>",
                "<data><name/></data>", "<data><name>" + "x".repeat(16385) + "</name></data>",
                "<!DOCTYPE data [<!ENTITY x SYSTEM 'file:///not-allowed'>]><data><name>&x;</name></data>")) {
            var expected = scope(xml, rules);
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> ExplicitMappingScalarProjection.project(xml, expected));
            assertEquals("Restricted scalar projection rejected", failure.getMessage());
        }
    }

    @Test void rejectsInvalidScalarLexicalForms() throws Exception {
        for (var type : List.of(ExplicitMappingManifest.ScalarType.INTEGER,
                ExplicitMappingManifest.ScalarType.DECIMAL, ExplicitMappingManifest.ScalarType.DATE)) {
            var bad = switch (type) {
                case INTEGER -> List.of("2147483648", "1.0", " 2");
                case DECIMAL -> List.of("NaN", "Infinity", "1e9");
                case DATE -> List.of("2025-02-29", "0000-01-01", "2026-1-01");
                default -> throw new AssertionError();
            };
            for (String value : bad) {
                String xml = "<data><name>" + value + "</name></data>";
                var expected = scope(xml, List.of(rule("/data/name", "/new/name", type)));
                assertThrows(IllegalArgumentException.class,
                        () -> ExplicitMappingScalarProjection.project(xml, expected));
            }
        }
    }
}
