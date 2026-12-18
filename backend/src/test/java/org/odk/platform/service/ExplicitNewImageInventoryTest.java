package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.util.HexFormat;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitNewImageInventoryTest {
    private static UUID id(long n) { return new UUID(0,n); }
    private static String instance(long n) { return "uuid:" + id(n); }
    private static byte[] png() { return HexFormat.of().parseHex("89504e470d0a1a0a01020304"); }

    private static ExplicitNewImageInventory.Binding binding(UUID receipt, UUID attempt, String revision) {
        return new ExplicitNewImageInventory.Binding(id(1),id(2),id(3),id(4),id(5),receipt,attempt,
                instance(8),instance(9),"a".repeat(64),"b".repeat(64),"c".repeat(64),revision);
    }

    @Test void exactCrossPlatformVectorAndInventoryMutation() {
        var binding = binding(id(6),id(7),"d".repeat(64));
        byte[] payload = png();
        var evidence = ExplicitNewImageInventory.compute(binding,"/data/photo","image/png",payload);
        assertEquals("4353a1de7e0dcc4e87350e22d5c9ee9f3e70e8ce9c31533ec991bee8870c4814", evidence.sha256());
        assertEquals("protected-efc58c219e3537e38ca535c42cd3e2272ccba38e6f04a60835be8d02f9193a06.png",evidence.filename());
        assertEquals("f5958ab8ce69c438bb8950fd301e17319a46f87d0f414609c00521453e8aea89",evidence.inventorySha256());
        assertEquals(12,evidence.bytes());
        assertArrayEquals(png(),payload);
        assertEquals(evidence,ExplicitNewImageInventory.compute(binding,"/data/photo","image/png",png()));
        for (var changed : java.util.List.of(binding(id(10),id(7),"d".repeat(64)),
                binding(id(6),id(11),"d".repeat(64)),binding(id(6),id(7),"e".repeat(64)))) {
            var altered = ExplicitNewImageInventory.compute(changed,"/data/photo","image/png",png());
            assertNotEquals(evidence.inventorySha256(),altered.inventorySha256());
        }
        assertNotEquals(evidence,ExplicitNewImageInventory.compute(binding,"/data/other","image/png",png()));
        payload[11] ^= 1;
        assertNotEquals(evidence,ExplicitNewImageInventory.compute(binding,"/data/photo","image/png",payload));
    }

    @Test void rejectsUnsupportedProfilesAndConflictingIdentities() {
        var b = binding(id(6),id(7),"d".repeat(64));
        for (String path : java.util.List.of("/data/meta/instanceID","/data/deprecatedID","/data/photo[1]",
                "/data/group/repeat/photo","/data/../photo","photo","/data/Meta/photo","/data/deviceID"))
            assertThrows(IllegalArgumentException.class, () ->
                ExplicitNewImageInventory.compute(b,path,"image/png",png()));
        for (String mime : java.util.List.of("image/webp","image/jpeg","image/png; charset=utf-8","IMAGE/PNG"))
            assertThrows(IllegalArgumentException.class, () ->
                ExplicitNewImageInventory.compute(b,"/data/photo",mime,png()));
        for (byte[] bytes : new byte[][]{new byte[0],new byte[1_500_001],new byte[12]})
            assertThrows(IllegalArgumentException.class, () ->
                ExplicitNewImageInventory.compute(b,"/data/photo","image/png",bytes));
        assertThrows(IllegalArgumentException.class, () -> binding(id(0),id(7),"d".repeat(64)));
        assertThrows(IllegalArgumentException.class, () -> binding(id(6),id(7),"D".repeat(64)));
        assertThrows(IllegalArgumentException.class, () ->
                new ExplicitNewImageInventory.Binding(id(1),id(2),id(3),id(4),id(5),id(6),id(7),
                        instance(8),instance(8),"a".repeat(64),"b".repeat(64),"c".repeat(64),"d".repeat(64)));
        byte[] jpeg = HexFormat.of().parseHex("ffd8ff000102030405060708");
        assertTrue(ExplicitNewImageInventory.compute(b,"/data/group/photo","image/jpeg",jpeg).filename().endsWith(".jpg"));
    }
}
