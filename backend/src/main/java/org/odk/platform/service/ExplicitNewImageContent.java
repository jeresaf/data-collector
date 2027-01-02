package org.odk.platform.service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Actual bounded full image decode. Known JDK readers, in-memory stream,
 * no temp files, metadata parsing or retained pixel buffer. Returns only
 * evidence of this exact snapshot; not an authorization or sanitation step.
 */
final class ExplicitNewImageContent {
    record Evidence(String mime, int width, int height, int bytes, String sha256) {}
    private ExplicitNewImageContent() {}

    static Evidence inspect(String mime, byte[] actualImage) {
        if (actualImage == null || actualImage.length < 12 ||
                actualImage.length > ExplicitNewImageContentProfile.MAX_BYTES) return null;
        byte[] snapshot = actualImage.clone();
        try {
            var size = ExplicitNewImageContentProfile.inspect(mime,snapshot);
            if (size == null) return null;
            String format = "image/png".equals(mime) ? "PNG" : "JPEG";
            String expectedReader = "image/png".equals(mime) ?
                    "com.sun.imageio.plugins.png.PNGImageReader" : "com.sun.imageio.plugins.jpeg.JPEGImageReader";
            ImageReader reader = null;
            var readers = ImageIO.getImageReadersByFormatName(format);
            while (readers.hasNext()) {
                var candidate = readers.next();
                if (reader == null && expectedReader.equals(candidate.getClass().getName())) reader = candidate;
                else candidate.dispose();
            }
            if (reader == null) return null;
            BufferedImage decoded = null;
            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(snapshot))) {
                var warning = new AtomicBoolean();
                reader.addIIOReadWarningListener((source,message)->warning.set(true));
                reader.setInput(input,true,true);
                if (reader.getWidth(0)!=size.width || reader.getHeight(0)!=size.height || warning.get()) return null;
                decoded = reader.read(0);
                if (decoded == null || warning.get() || decoded.getWidth()!=size.width ||
                        decoded.getHeight()!=size.height) return null;
                return new Evidence(mime,size.width,size.height,snapshot.length,
                        ExplicitNewImageApproval.sha256(snapshot));
            } finally {
                if (decoded != null) decoded.flush();
                reader.dispose();
            }
        } catch (Exception rejected) {
            return null;
        } finally {
            Arrays.fill(snapshot,(byte)0);
        }
    }
}
