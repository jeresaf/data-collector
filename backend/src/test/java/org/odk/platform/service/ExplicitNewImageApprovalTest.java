package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitNewImageApprovalTest {
    private static final String KEY_SHA = "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9";
    private static final String SCOPE_SHA = "a99ec31f711d1981c2df67fe261fb374ae2d763041a76d240b229e7e42007415";
    private static final String SIGNATURE = "0WrqBjJIo5ILjxlSe7xxnRYKxVRBhnJZJzLBfWEhLT9f1VB7TIvENoYm6AA0iX9DhxS05AsGs2KsR9SzjLPbAQ";
    private static UUID id(long n) { return new UUID(0,n); }
    private static String instance(long n) { return "uuid:"+id(n); }
    private static byte[] png() { return HexFormat.of().parseHex("89504e470d0a1a0a01020304"); }
    private static ExplicitNewImageInventory.Binding binding(UUID receipt, UUID attempt, String revision) {
        return new ExplicitNewImageInventory.Binding(id(1),id(2),id(3),id(4),id(5),receipt,attempt,instance(8),
                instance(9),"a".repeat(64),"b".repeat(64),"c".repeat(64),revision);
    }
    private static ExplicitNewImageApproval.Scope scope() {
        return new ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
                "f5958ab8ce69c438bb8950fd301e17319a46f87d0f414609c00521453e8aea89",
                "1".repeat(64),"2".repeat(64),KEY_SHA,1790000001,1790000060);
    }
    private static ExplicitNewImageApproval.Expected expected(ExplicitNewImageInventory.Binding b, String path,
            String sha, long notBefore, long expiresAt) {
        return new ExplicitNewImageApproval.Expected(b,path,"image/png",sha,KEY_SHA,"4".repeat(64),notBefore,expiresAt);
    }
    @Test void independentSignatureVectorAndVetoChecks() throws Exception {
        var b = binding(id(6),id(7),"d".repeat(64));
        var scope = scope();
        var envelope = new ExplicitNewImageApproval.Envelope(scope,SIGNATURE);
        var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder()
                .decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")));
        var expected = expected(b,"/data/photo",SCOPE_SHA,1790000000,1790000090);
        assertEquals(SCOPE_SHA,ExplicitNewImageApproval.sha256(ExplicitNewImageApproval.canonicalBytes(scope)));
        var calls = new AtomicInteger();
        var proof = ExplicitNewImageApproval.inspect(envelope,expected,key,1790000002,png(),(bound,statement)->{
            assertEquals(b,bound);
            assertEquals(scope,statement);
            calls.incrementAndGet();
            return false;
        });
        assertEquals("VERIFIED_NEW_IMAGE_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",proof.state());
        assertEquals(2,calls.get());
        assertFalse(proof.canTransfer() || proof.canReadHistoricalAnswers() || proof.canFinalize() || proof.canSubmit());
        calls.set(0);
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspect(
                envelope,expected,key,1790000002,png(),(bound,statement)-> calls.incrementAndGet()==2).state());
        assertEquals(2,calls.get());
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspect(
                envelope,expected,key,1790000002,png(),(bound,statement)->{throw new IllegalStateException();}).state());
    }

    @Test void inventoryScopeKeyAndTimingCannotBeSubstituted() throws Exception {
        var b = binding(id(6),id(7),"d".repeat(64));
        var s = scope();
        var envelope = new ExplicitNewImageApproval.Envelope(s,SIGNATURE);
        var key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder()
                .decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")));
        var valid = expected(b,"/data/photo",SCOPE_SHA,1790000000,1790000090);
        ExplicitNewImageApproval.CurrentVeto live = (binding,scope)->false;
        String blocked = "BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE";
        for (var e : java.util.List.of(expected(binding(id(10),id(7),"d".repeat(64)),"/data/photo",SCOPE_SHA,1790000000,1790000090),
                expected(binding(id(6),id(11),"d".repeat(64)),"/data/photo",SCOPE_SHA,1790000000,1790000090),
                expected(binding(id(6),id(7),"e".repeat(64)),"/data/photo",SCOPE_SHA,1790000000,1790000090),
                expected(b,"/data/other",SCOPE_SHA,1790000000,1790000090),
                expected(b,"/data/photo","f".repeat(64),1790000000,1790000090),
                expected(b,"/data/photo",SCOPE_SHA,1790000002,1790000090),
                expected(b,"/data/photo",SCOPE_SHA,1790000000,1790000050))) {
            assertEquals(blocked,ExplicitNewImageApproval.inspect(envelope,e,key,1790000002,png(),live).state());
        }
        for(long now : new long[]{1790000000,1790000060,1790000090})
            assertEquals(blocked,ExplicitNewImageApproval.inspect(envelope,valid,key,now,png(),live).state());
        var other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        assertEquals(blocked,ExplicitNewImageApproval.inspect(envelope,valid,other,1790000002,png(),live).state());
        assertEquals(blocked,ExplicitNewImageApproval.inspect(envelope,valid,key,1790000002,png(),null).state());
        var changed = png(); changed[11] ^= 1;
        assertEquals(blocked,ExplicitNewImageApproval.inspect(envelope,valid,key,1790000002,changed,live).state());
        var bad = new ExplicitNewImageApproval.Envelope(s,"1"+SIGNATURE.substring(1));
        assertEquals(blocked,ExplicitNewImageApproval.inspect(bad,valid,key,1790000002,png(),live).state());
        assertThrows(IllegalArgumentException.class,()->new ExplicitNewImageApproval.Expected(b,"/data/photo",
                "image/png",SCOPE_SHA,KEY_SHA,KEY_SHA,1790000000,1790000090));
        assertThrows(IllegalArgumentException.class,()->new ExplicitNewImageApproval.Scope(s.approvalId(),s.inventorySha256(),
                s.approvalEvidenceSha256(),s.policySha256(),KEY_SHA,1790000000,1790000121));
    }
}
