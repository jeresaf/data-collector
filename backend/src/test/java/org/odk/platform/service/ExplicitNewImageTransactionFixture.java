package org.odk.platform.service;

import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

/**
 * Test-classpath-only synthetic image approval. No production issuer, parent
 * receipt, operational revision or capture attestation is created. The generic
 * protected intake exercise uses its own actual actor/work/attempt authorization.
 */
public final class ExplicitNewImageTransactionFixture {
    public static final String TARGET = """
        <h:html xmlns:h="http://www.w3.org/1999/xhtml" xmlns="http://www.w3.org/2002/xforms">
          <h:head><h:title>New image candidate</h:title><model>
            <instance><data id="m2_http_form" version="3"><meta><instanceID/><deprecatedID/></meta><name/><photo/></data></instance>
            <bind nodeset="/data/meta/instanceID" type="string"/>
            <bind nodeset="/data/meta/deprecatedID" type="string"/>
            <bind nodeset="/data/name" type="string"/>
            <bind nodeset="/data/photo" type="binary"/>
          </model></h:head>
          <h:body><input ref="/data/name"><label>Name</label></input>
            <upload ref="/data/photo" mediatype="image/*"><label>New photo</label></upload>
          </h:body>
        </h:html>
        """.strip();
    public static final String VALUE="Synthetic media transaction";
    private static final long NOW=1790000002;
    private static final String PATH="/data/photo";
    private static final String MIME="image/png";
    private final byte[] png=Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=");
    private final ExplicitNewImageApproval.Expected expected;
    private final ExplicitNewImageApproval.Envelope envelope;
    private final PublicKey key;
    private final String packageSha,wire,filename,xml;
    public ExplicitNewImageTransactionFixture(UUID project,UUID actor,UUID work,UUID source,UUID target,
            UUID attempt,String sourceInstance,String instance) throws Exception {
        var binding=new ExplicitNewImageInventory.Binding(project,actor,work,source,target,UUID.randomUUID(),attempt,
                sourceInstance,instance,ExplicitNewImageApproval.sha256(TARGET.getBytes(StandardCharsets.UTF_8)),
                "b".repeat(64),"c".repeat(64),"d".repeat(64));
        var inventory=ExplicitNewImageInventory.compute(binding,PATH,MIME,png);
        var pair=KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        key=pair.getPublic();
        String publicKeySha=ExplicitNewImageApproval.sha256(key.getEncoded());
        var scope=new ExplicitNewImageApproval.Scope(UUID.randomUUID(),inventory.inventorySha256(),
                "1".repeat(64),"2".repeat(64),publicKeySha,NOW-1,NOW+60);
        byte[] canonical=ExplicitNewImageApproval.canonicalBytes(scope);
        var signer=Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(canonical);
        envelope=new ExplicitNewImageApproval.Envelope(scope,Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign()));
        expected=new ExplicitNewImageApproval.Expected(binding,PATH,MIME,ExplicitNewImageApproval.sha256(canonical),
                publicKeySha,"4".repeat(64),NOW-2,NOW+90);
        filename=inventory.filename();
        xml="<data id=\"m2_http_form\" version=\"3\"><meta><instanceID>"+instance+
                "</instanceID><deprecatedID>"+sourceInstance+"</deprecatedID></meta><name>"+VALUE+
                "</name><photo>"+filename+"</photo></data>";
        byte[] bytes=xml.getBytes(StandardCharsets.UTF_8);
        byte[] frame=ExplicitNewImageFrozenFrame.encode(expected.scopeSha256(),inventory.inventorySha256(),
                PATH,filename,MIME,bytes,png);
        try { packageSha=ExplicitNewImageFrozenFrame.sha(frame); }
        finally { java.util.Arrays.fill(frame,(byte)0); }
        wire=ProtectedSubmissionCommitment.fromFrozenImage(new ProtectedSubmissionCommitment.Binding(project,actor,
                work,source,target,attempt,instance,RecordWorkService.WorkType.AMENDMENT),bytes,filename,MIME,png);
    }
    public String wireSha256(){return wire;}
    public UUID receiptId(){return expected.binding().receipt();}
    public String filename(){return filename;}
    public String xml(){return xml;}
    public String imageSha256(){return ExplicitNewImageApproval.sha256(png);}
    public byte[] image(){return png.clone();}
    public Owned open(boolean veto) {
        var parts=new LinkedMultiValueMap<String,MultipartFile>();
        parts.add("xml_submission_file",new MockMultipartFile("xml_submission_file","submission.xml","text/xml",
                xml.getBytes(StandardCharsets.UTF_8)));
        parts.add(filename,new MockMultipartFile(filename,filename,MIME,png.clone()));
        return qualifyIncoming(parts,veto);
    }

    /**
     * Qualify the actual parsed HTTP body against server-owned pins. The
     * caller must persist only the returned immutable snapshot. This is a
     * test-classpath synthetic approval, never an operational V2 receipt.
     */
    public Owned qualifyIncoming(MultiValueMap<String,MultipartFile> parts,boolean veto) {
        var checks=new java.util.concurrent.atomic.AtomicInteger();
        var snapshot=ExplicitNewImageWireProbe.qualify(envelope,expected,key,NOW,packageSha,wire,TARGET,
                Map.of("/data/name",VALUE),parts,(b,s)->veto && checks.incrementAndGet()==11);
        if(snapshot==null)return null;
        return new Owned(snapshot);
    }
    public static final class Owned implements AutoCloseable {
        private final ExplicitNewImageWireProbe.QualifiedSnapshot snapshot;
        private Owned(ExplicitNewImageWireProbe.QualifiedSnapshot snapshot){this.snapshot=snapshot;}
        public MultiValueMap<String,MultipartFile> parts(){return snapshot.parts();}
        public CompletionPin pin(UUID form,UUID clientRequest){
            return new CompletionPin(snapshot.completionPin(form,clientRequest));
        }
        @Override public void close(){snapshot.close();}
    }
    // Test-only pin held separately from the closed immutable multipart adapter.
    public static final class CompletionPin {
        private final ExplicitNewImageCompletionProfile.Pin pin;
        private CompletionPin(ExplicitNewImageCompletionProfile.Pin pin){this.pin=pin;}
        public String reconcile(RecordWorkService.AttemptStatus status){
            return ExplicitNewImageCompletionCandidate.inspect(pin,status);
        }
    }
}
