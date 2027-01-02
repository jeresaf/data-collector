package org.odk.platform.service;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Inert candidate for the restricted delivery wire contract. No Spring bean,
 * endpoint, database reader, signature verification or permission decision.
 * A receipt supplied to this helper is NOT proof of authorization. Any future
 * operational caller must independently establish committed consumption,
 * consent, signing custody, mobile identity and current vetoes.
 * Never log the values or their commitment (which is not a confidentiality primitive).
 */
final class ExplicitMappingRestrictedDeliveryCandidate {
    private final Map<String, String> answers;
    private final String commitmentSha256;

    private ExplicitMappingRestrictedDeliveryCandidate(Map<String, String> answers, String commitment) {
        this.answers = Collections.unmodifiableMap(new LinkedHashMap<>(answers));
        this.commitmentSha256 = commitment;
    }

    Map<String, String> answers() { return answers; }
    String commitmentSha256() { return commitmentSha256; }
    boolean canTransfer() { return false; }
    boolean canSubmit() { return false; }

    @Override public String toString() { return "RestrictedDeliveryCandidate[redacted]"; }

    static ExplicitMappingRestrictedDeliveryCandidate prepare(
            ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt,
            String sourceXForm, String targetXForm, String sourceXml, JavaRosaFormLoader loader) {
        try {
            if (envelope == null || receipt == null) throw rejected();
            var scope = envelope.scope().mapping();
            var identity = scope.identity();
            if (!identity.grantId().equals(receipt.grantId()) ||
                    !identity.recommendationId().equals(receipt.recommendationId()) ||
                    !nonNil(receipt.receiptId()) || !nonNil(receipt.requestId()))
                throw rejected();
            if (!ExplicitMappingNativeValueProbe.accepts(sourceXForm, targetXForm, sourceXml, scope, loader))
                throw rejected();

            var projected = ExplicitMappingScalarProjection.project(sourceXml, scope);
            return new ExplicitMappingRestrictedDeliveryCandidate(projected,
                    commitment(envelope, receipt, projected));
        } catch (Exception failure) {
            throw rejected();
        }
    }

    // Pure framing for cross-platform synthetic vectors. This is not a
    // projection, signature verification, or authorization decision.
    static String commitment(ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt, Map<String, String> answers) {
        byte[] frame = wireFrame(envelope, receipt, answers);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(frame));
        } catch (Exception failure) {
            throw rejected();
        } finally {
            java.util.Arrays.fill(frame, (byte) 0);
        }
    }

    // Internal synthetic wire contract only. Do not expose these clear bytes
    // without a separately qualified operational authorization boundary.
    static byte[] wireFrame(ExplicitMappingConsentBoundEnvelope.Envelope envelope,
            ExplicitMappingConsumptionService.Receipt receipt, Map<String, String> answers) {
        try {
            var scope = envelope.scope().mapping();
            var identity = scope.identity();
            if (!identity.grantId().equals(receipt.grantId()) ||
                    !identity.recommendationId().equals(receipt.recommendationId()) ||
                    !nonNil(receipt.receiptId()) || !nonNil(receipt.requestId()))
                throw rejected();
            if (answers == null || answers.size() != scope.manifest().rules().size()) throw rejected();
            var snapshot = Map.copyOf(answers);
            var expectedPaths = scope.manifest().rules().stream()
                    .map(ExplicitMappingManifest.FieldRule::targetPath)
                    .collect(java.util.stream.Collectors.toSet());
            if (!snapshot.keySet().equals(expectedPaths)) throw rejected();
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                frame(out, "DATA_COLLECTOR_RESTRICTED_DELIVERY_CANDIDATE_V1".getBytes(StandardCharsets.US_ASCII));
                frame(out, ExplicitMappingConsentBoundEnvelope.canonicalBytes(envelope.scope()));
                frame(out, Base64.getUrlDecoder().decode(envelope.signatureBase64Url()));
                frame(out, receipt.receiptId().toString().getBytes(StandardCharsets.US_ASCII));
                frame(out, receipt.requestId().toString().getBytes(StandardCharsets.US_ASCII));
                out.writeInt(scope.manifest().rules().size());
                for (var rule : scope.manifest().rules()) {
                    String value = snapshot.get(rule.targetPath());
                    if (value.length() > 16_384 || value.codePoints().allMatch(
                            c -> Character.isWhitespace(c) || Character.isSpaceChar(c)) ||
                            !StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw rejected();
                    frame(out, rule.targetPath().getBytes(StandardCharsets.US_ASCII));
                    frame(out, rule.type().name().getBytes(StandardCharsets.US_ASCII));
                    frame(out, value.getBytes(StandardCharsets.UTF_8));
                }
            }
            if (bytes.size() > 2_097_152) throw rejected();
            return bytes.toByteArray();
        } catch (Exception failure) {
            throw rejected();
        }
    }

    private static boolean nonNil(UUID value) {
        return value != null && !value.equals(new UUID(0, 0));
    }

    private static void frame(DataOutputStream out, byte[] value) throws java.io.IOException {
        out.writeInt(value.length);
        out.write(value);
    }

    private static IllegalArgumentException rejected() {
        return new IllegalArgumentException("Restricted delivery candidate rejected");
    }
}
