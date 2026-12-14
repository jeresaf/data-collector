package org.odk.platform.service;

import org.javarosa.core.model.Constants;
import org.javarosa.core.model.data.StringData;
import org.javarosa.form.api.FormEntryController;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;

/**
 * Internal, disposable native value-validation probe. No delivery, persistent
 * draft or submission authority. Returns no answer values or form instance.
 */
final class ExplicitMappingNativeValueProbe {
    private ExplicitMappingNativeValueProbe() { }

    static boolean accepts(String sourceXForm, String targetXForm, String sourceXml,
            ExplicitMappingAuthorizationEnvelope.Scope scope, JavaRosaFormLoader loader) {
        try {
            if (!fingerprint(sourceXForm, scope.identity().sourceXFormSha256()) ||
                    !fingerprint(targetXForm, scope.identity().targetXFormSha256())) return false;
            var schema = NativeTypedMappingSchemaProbe.inspectExplicit(
                    sourceXForm, targetXForm, scope.manifest(), loader);
            if (schema.size() != scope.manifest().rules().size() || schema.isEmpty() ||
                    schema.stream().anyMatch(e -> !"NATIVE_EXPLICIT_CANDIDATE_ONLY".equals(e.state())))
                return false;
            Map<String, String> values = ExplicitMappingScalarProjection.project(sourceXml, scope);
            // A fresh native entry model; never mutate an existing user's draft.
            var form = FormDefinition.createNew(targetXForm, scope.identity().targetFormVersionId().toString());
            var applied = new HashSet<String>();
            for (int steps=0; steps<10000; steps++) {
                int event = form.stepToNextEvent();
                if (event == FormEntryController.EVENT_END_OF_FORM)
                    return applied.equals(values.keySet());
                if (event != FormEntryController.EVENT_QUESTION) continue;
                var prompt = form.getCurrentPrompt();
                if (prompt == null) return false;
                // Match the full native reference, not only the leaf name.
                String path = prompt.getIndex().getReference().toString(false);
                if (!values.containsKey(path)) continue;
                if (!applied.add(path) || form.isCurrentReadOnly()) return false;
                var rule = scope.manifest().rules().stream()
                        .filter(r -> r.targetPath().equals(path)).findFirst().orElseThrow();
                int expectedType = switch (rule.type()) {
                    case TEXT -> Constants.DATATYPE_TEXT;
                    case INTEGER -> Constants.DATATYPE_INTEGER;
                    case DECIMAL -> Constants.DATATYPE_DECIMAL;
                    case DATE -> Constants.DATATYPE_DATE;
                };
                if (form.getCurrentDataType() != expectedType) return false;
                String value = values.get(path);
                var answer = rule.type() == ExplicitMappingManifest.ScalarType.TEXT
                        ? new StringData(value) : form.parseAnswer(value);
                if (answer == null || form.answerQuestion(answer) != FormEntryController.ANSWER_OK)
                    return false;
            }
            return false;
        } catch (Exception rejected) {
            return false;
        }
    }

    private static boolean fingerprint(String xml, String expected) throws Exception {
        return xml != null && !xml.isBlank() && xml.length() <= 8_388_608 &&
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(xml.getBytes(StandardCharsets.UTF_8))).equals(expected);
    }
}
