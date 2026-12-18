package org.odk.platform.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Inert commitment for a candidate new, direct image accompanying an explicit
 * scalar amendment. This does NOT authorize media, establish capture origin,
 * validate image decoding or qualify the XForm path. A future admission gate
 * must independently establish all of those facts and verify the signed scope,
 * consent, receipt, native schema, revision, and immutable multipart bytes.
 * No persistence, controller, historical-media read or acceptance is added.
 */
final class ExplicitNewImageInventory {
    private ExplicitNewImageInventory() {}
    private static final int MAX_IMAGE = 1_500_000;
    private static final Pattern PATH = Pattern.compile("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,2}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final UUID ZERO = new UUID(0, 0);

    record Binding(UUID project, UUID actor, UUID work, UUID source, UUID target,
                   UUID receipt, UUID attempt, String sourceInstance, String reservedInstance,
                   String targetXFormSha256, String envelopeSha256, String signatureSha256,
                   String revisionSha256) {
        Binding {
            for (UUID id : List.of(project, actor, work, source, target, receipt, attempt))
                require(!ZERO.equals(id));
            require(validInstance(sourceInstance) && validInstance(reservedInstance) &&
                    !sourceInstance.equals(reservedInstance));
            for (String digest : List.of(targetXFormSha256, envelopeSha256, signatureSha256, revisionSha256))
                require(HASH.matcher(digest).matches());
        }
    }

    record Evidence(String fieldPath, String filename, String mime, int bytes,
                    String sha256, String inventorySha256) {}

    static Evidence compute(Binding binding, String path, String mime, byte[] image) {
        Objects.requireNonNull(binding);
        require(path != null && path.length() <= 128 && PATH.matcher(path).matches());
        for (String segment : path.substring(1).split("/"))
            require(!List.of("meta", "instanceid", "deprecatedid", "deviceid").contains(segment.toLowerCase(Locale.ROOT)));
        require(image != null && image.length >= 12 && image.length <= MAX_IMAGE);
        byte[] snapshot = image.clone();
        try {
            String extension;
            if ("image/png".equals(mime) && startsWith(snapshot, 0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a))
                extension = "png";
            else if ("image/jpeg".equals(mime) && startsWith(snapshot, 0xff,0xd8,0xff))
                extension = "jpg";
            else throw new IllegalArgumentException("Unsupported new image candidate");
            String sha = hex(hash().digest(snapshot));
            String name = "protected-" + hex(hash().digest((binding.reservedInstance() +
                    "\ndirect\n" + path + "\n" + sha).getBytes(StandardCharsets.UTF_8))) + "." + extension;
            MessageDigest inventory = hash();
            for (String field : List.of("DC_EXPLICIT_NEW_IMAGE_INVENTORY_V1",
                    binding.project().toString(), binding.actor().toString(), binding.work().toString(),
                    binding.source().toString(), binding.target().toString(), binding.receipt().toString(),
                    binding.attempt().toString(), binding.sourceInstance(), binding.reservedInstance(),
                    binding.targetXFormSha256(), binding.envelopeSha256(), binding.signatureSha256(),
                    binding.revisionSha256(), path, name, mime, Integer.toString(snapshot.length), sha)) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                inventory.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                inventory.update(bytes);
            }
            return new Evidence(path, name, mime, snapshot.length, sha, hex(inventory.digest()));
        } finally {
            Arrays.fill(snapshot, (byte) 0);
        }
    }

    private static boolean validInstance(String instance) {
        if (instance == null || !instance.startsWith("uuid:")) return false;
        try {
            UUID parsed = UUID.fromString(instance.substring(5));
            return !ZERO.equals(parsed) && instance.equals("uuid:" + parsed);
        } catch (IllegalArgumentException ignored) { return false; }
    }

    private static boolean startsWith(byte[] data, int... prefix) {
        if (data.length < prefix.length) return false;
        for (int i=0; i<prefix.length; i++)
            if ((data[i] & 255) != prefix[i]) return false;
        return true;
    }

    private static String hex(byte[] digest) { return HexFormat.of().formatHex(digest); }
    private static MessageDigest hash() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }
    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("Invalid new image candidate");
    }
}
