package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.util.Base64;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitNewImageContentTest {
    private static byte[] bytes(String value) { return Base64.getDecoder().decode(value); }

    @Test void fullNativeDecoderAndExactBytes() {
        check("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=","886eca293713dd0dc77ee8c492c64e81359f6e0286b79d5f6df20c506466d1e2");
        check("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAFElEQVR4nGP4z8DwHwyBNBAw/AcAR8oI+ItOQ4UAAAAASUVORK5CYII=","f6b373ee62d8abe053e1decceb83b38627e0ce3df932ce72729f10a2e6e8fc58");
        check("image/jpeg","/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwD6v+APhXRb/wCBHw4ubnR7C4uZvDemySzS2qM8jm1jJZiRkkkkkmiiiv8AP3Ov+Rniv+vk/wD0pn45mP8Avtb/ABS/Nn//2Q==","1f767c69d4ce75709f77a34676b178b1d35c7d30fd31743ae68fb7e2ad319fd3");
    }

    private static void check(String mime, String encoded, String hash) {
        byte[] image = bytes(encoded);
        byte[] original = image.clone();
        var evidence = ExplicitNewImageContent.inspect(mime,image);
        assertNotNull(evidence);
        assertEquals(2,evidence.width());
        assertEquals(2,evidence.height());
        assertEquals(mime,evidence.mime());
        assertEquals(image.length,evidence.bytes());
        assertEquals(hash,evidence.sha256());
        assertArrayEquals(original,image);
        assertNull(ExplicitNewImageContent.inspect("image/png".equals(mime)?"image/jpeg":"image/png",image));
        assertNull(ExplicitNewImageContent.inspect(mime,Arrays.copyOf(image,image.length+1)));
    }

    @Test void malformedAndUnsupportedBytesFailClosed() {
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAC0lEQVR4nGNlQAYAAFQABh4+QxAAAAAASUVORK5CYII="); // bad_filter
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAC0lEQVR4nGNgAAMAAAcAAbKGrPQAAAAASUVORK5CYII="); // bad_inflate_short
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAC0lEQVR4nGNgQAEAAA8AAbVWKT4AAAAASUVORK5CYII="); // bad_inflate_extra
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAG0lEQVR4nGP4z8DAAMIM////ZwAAHu8E/GdhcmJhZ2X6oHSoAAAAAElFTkSuQmCC"); // bad_zlib_trailing
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAEAAAABAACAIAAAB9wbNAAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII="); // bad_dimensions
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAGK06rlAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII="); // bad_interlace
        reject("image/png","iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAADnRFWHRjb250ZXh0AGhpZGRlbgDOr+wAAAAUSURBVHicY/jPwMAAwgz///9nAAAe7wT8o8i09wAAAABJRU5ErkJggg=="); // bad_ancillary
        reject("image/jpeg","/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wgARCAACAAIDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAf/xAAVAQEBAAAAAAAAAAAAAAAAAAAGCP/aAAwDAQACEAMQAAABq4n4b//EABcQAAMBAAAAAAAAAAAAAAAAAAIDBQT/2gAIAQEAAQUCgZUnC//EABkRAAEFAAAAAAAAAAAAAAAAAAABAgQzcf/aAAgBAwEBPwGRc/VP/8QAGhEAAAcAAAAAAAAAAAAAAAAAAAEDBDRysf/aAAgBAgEBPwF7JVsej//EABsQAAIBBQAAAAAAAAAAAAAAAAECAwAEBSIx/9oACAEBAAY/AsczQozG2jJJXuor/8QAFhABAQEAAAAAAAAAAAAAAAAAAQAx/9oACAEBAAE/IT8SlVbN/9oADAMBAAIAAwAAABD3/8QAFxEAAwEAAAAAAAAAAAAAAAAAAAFR8P/aAAgBAwEBPxDYrP/EABYRAAMAAAAAAAAAAAAAAAAAAABR8P/aAAgBAgEBPxCSx//EABYQAQEBAAAAAAAAAAAAAAAAAAEAEf/aAAgBAQABPxBH1Cqoomqqqt//2Q=="); // bad_progressive
        reject("image/jpeg","/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAMCAgMCAgMDAwMEAwMEBQgFBQQEBQoHBwYIDAoMDAsKCwsNDhIQDQ4RDgsLEBYQERMUFRUVDA8XGBYUGBIUFRT/2wBDAQMEBAUEBQkFBQkUDQsNFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBT/wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwAA/9k="); // bad_jpeg_entropy
        reject("image/png","iVBORw0KGgoBAgME");
        byte[] corrupt = bytes("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=");
        corrupt[29] ^= 1;
        assertNull(ExplicitNewImageContent.inspect("image/png",corrupt));
        assertNull(ExplicitNewImageContent.inspect("image/png",new byte[1_500_001]));
        assertNull(ExplicitNewImageContent.inspect("image/png",null));
    }

    private static void reject(String mime, String encoded) {
        byte[] image = bytes(encoded);
        assertNull(ExplicitNewImageContentProfile.inspect(mime,image));
        assertNull(ExplicitNewImageContent.inspect(mime,image));
    }
}
