package org.odk.platform.service;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ExplicitNewImageTargetProbeTest {
    private final UUID work = new UUID(0,1);
    private final UUID source = new UUID(0,2);
    private final UUID target = new UUID(0,3);
    private static final String IMAGE = "/data/photo";
    private static final Set<String> SCALARS = Set.of("/data/name");
    private static final String FORM = """
        <h:html xmlns:h="http://www.w3.org/1999/xhtml" xmlns="http://www.w3.org/2002/xforms">
          <h:head><h:title>New image candidate</h:title><model>
            <instance><data id="household" version="2"><meta><instanceID/><deprecatedID/></meta><name/><photo/></data></instance>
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
    private static String sourceForm() {
        return FORM.replace("version=\"2\"","version=\"1\"")
                .replace("<deprecatedID/>","").replace("<photo/>","")
                .replace("<bind nodeset=\"/data/meta/deprecatedID\" type=\"string\"/>","")
                .replace("<bind nodeset=\"/data/photo\" type=\"binary\"/>","")
                .replace("<upload ref=\"/data/photo\" mediatype=\"image/*\"><label>New photo</label></upload>","");
    }
    private static String hash(String xml) {
        return ExplicitNewImageApproval.sha256(xml.getBytes(StandardCharsets.UTF_8));
    }
    private boolean accepts(String xml) {
        return ExplicitNewImageTargetProbe.accepts(xml,hash(xml),target,IMAGE,SCALARS);
    }
    private ExplicitMappingManifest manifest(String old, String next) {
        return new ExplicitMappingManifest(work,source,target,hash(old),hash(next),
                List.of(new ExplicitMappingManifest.FieldRule("/data/name","/data/name",
                        ExplicitMappingManifest.ScalarType.TEXT)));
    }

    @Test void exactNativeTargetAndSeparateScalarEvidence() {
        assertTrue(accepts(FORM));
        assertFalse(ExplicitNewImageTargetProbe.accepts(FORM,"0".repeat(64),target,IMAGE,SCALARS));
        assertFalse(ExplicitNewImageTargetProbe.accepts(FORM,hash(FORM),target,IMAGE,Set.of(IMAGE)));
        var loader = new JavaRosaFormLoader();
        var manifest = manifest(sourceForm(),FORM);
        var oldGate = NativeTypedMappingSchemaProbe.inspectExplicit(sourceForm(),FORM,manifest,loader);
        assertEquals("BLOCKED_STATIC_POLICY",oldGate.get(0).state());
        var candidate = NativeTypedMappingSchemaProbe.inspectExplicitNewImage(sourceForm(),FORM,manifest,IMAGE,loader);
        assertEquals("STATIC_EXPLICIT_NEW_IMAGE_CANDIDATE_ONLY",candidate.get(0).staticState());
        assertEquals("NATIVE_EXPLICIT_NEW_IMAGE_SCHEMA_CANDIDATE_ONLY",candidate.get(0).state());
        assertFalse(candidate.get(0).canTransfer());
        assertEquals("BLOCKED_STATIC_POLICY",NativeTypedMappingSchemaProbe.inspectExplicitNewImage(
                sourceForm().replace("Name","Different name"),FORM,manifest,IMAGE,loader).get(0).state());
    }

    @Test void nativeAndStaticTargetProfileRefuseUnsupportedVariantsEvenWithFreshHashes() {
        String upload = "<upload ref=\"/data/photo\" mediatype=\"image/*\"><label>New photo</label></upload>";
        for (String changed : List.of(
                FORM.replace("image/*","audio/*"),
                FORM.replace("type=\"binary\"","type=\"string\""),
                FORM.replace("<photo/>","<photo>old.jpg</photo>"),
                FORM.replace("<photo/>","<photo/><photo/>"),
                FORM.replace(upload,upload + upload),
                FORM.replace("/data/photo\" mediatype","/data/other\" mediatype"),
                FORM.replace("type=\"binary\"","type=\"binary\" readonly=\"true()\""),
                FORM.replace("type=\"string\"/>","type=\"string\" calculate=\"1\"/>"),
                FORM.replace("</model>","<instance id=\"external\" src=\"https://example.invalid/form\"/></model>"),
                FORM.replace(upload,"<repeat nodeset=\"/data/photo\">"+upload+"</repeat>"),
                FORM.replace("</h:body>","<action><setvalue ref=\"/data/photo\" value=\"'old.jpg'\"/></action></h:body>"),
                FORM.replace("</model>","<bind nodeset=\"/data/photo\" type=\"binary\"/></model>"),
                FORM.replace("<photo/>","<photo/><other/>").replace("</model>","<bind nodeset=\"/data/other\" type=\"binary\"/></model>"),
                "<!DOCTYPE html [<!ENTITY attacker SYSTEM \"file:///etc/passwd\">]>" + FORM)) {
            assertFalse(accepts(changed));
        }
    }

    @Test void historicalPathCollisionRemainsDenied() {
        String old = sourceForm().replace("<name/>","<name/><photo/>");
        var candidate = NativeTypedMappingSchemaProbe.inspectExplicitNewImage(old,FORM,manifest(old,FORM),
                IMAGE,new JavaRosaFormLoader());
        assertEquals("BLOCKED_NEW_IMAGE_HISTORICAL_PATH_COLLISION",candidate.get(0).staticState());
        assertFalse(candidate.get(0).canTransfer());
    }

    @Test void signedInventoryAndExactTargetAreQualifiedTogether() throws Exception {
        assertEquals("ca2cd79c13f58c109de7056fcda15efd5b471a8ee5c41f869ba2659ff47932c0",hash(FORM));
        UUID reserved = new UUID(0,9);
        var binding = new ExplicitNewImageInventory.Binding(new UUID(0,1),new UUID(0,2),new UUID(0,3),
                new UUID(0,4),new UUID(0,5),new UUID(0,6),new UUID(0,7),"uuid:"+new UUID(0,8),
                "uuid:"+reserved,hash(FORM),"b".repeat(64),"c".repeat(64),"d".repeat(64));
        var scope = new ExplicitNewImageApproval.Scope(UUID.fromString("00000000-0000-0000-0000-000000000012"),
                "45ed8c64c470fa76953fd4d02bbd431ea737ecd8c629e24cead17d5a08556a5e","1".repeat(64),"2".repeat(64),
                "06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9",1790000001,1790000060);
        var env = new ExplicitNewImageApproval.Envelope(scope,
                "OdOkZ_OBoo5nvvuZqbNqiFY76A-zAfNhIrEx7tREUaIPNv6sd8F_e7ZV5Ggo91zxTD330Ij9aooUwB24L7QjDw");
        var expected = new ExplicitNewImageApproval.Expected(binding,IMAGE,"image/png",
                "efcdf5db714395ca91497758820074fe55c64133bb628d14a80e60137f498ec7","06e3fd8fda29bb60ab59557de61edb0aecdb231134be30e75b455f8e1b792fa9","4".repeat(64),
                1790000000,1790000090);
        var key = java.security.KeyFactory.getInstance("Ed25519").generatePublic(new java.security.spec.X509EncodedKeySpec(
                java.util.Base64.getDecoder().decode("MCowBQYDK2VwAyEA11qYAYKxCrfVS/7TyWQHOg7hcvPapiMlrwIaaPcHURo=")));
        byte[] image = java.util.HexFormat.of().parseHex("89504e470d0a1a0a01020304");
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        var proof = ExplicitNewImageApproval.inspectTarget(env,expected,key,1790000002,image,FORM,SCALARS,
                (bound,statement)->{ checks.incrementAndGet(); return false; });
        assertEquals("VERIFIED_NEW_IMAGE_TARGET_AND_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",proof.state());
        assertEquals(4,checks.get());
        assertFalse(proof.canTransfer() || proof.canFinalize() || proof.canSubmit());
        checks.set(0);
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectTarget(
                env,expected,key,1790000002,image,FORM,SCALARS,(bound,statement)->checks.incrementAndGet()==3).state());
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectTarget(
                env,expected,key,1790000002,image,FORM.replace("New photo","Changed"),SCALARS,(bound,statement)->false).state());
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectDecodedTarget(
                env,expected,key,1790000002,image,FORM,SCALARS,(bound,statement)->false).state());
        var decodedScope = new ExplicitNewImageApproval.Scope(scope.approvalId(),"915add2b79419678d232feca96dc3f9983f9f0e3fd24105f2870e90b0430eac0",
                scope.approvalEvidenceSha256(),scope.policySha256(),scope.signingKeySha256(),scope.issuedAt(),scope.expiresAt());
        var decodedEnv = new ExplicitNewImageApproval.Envelope(decodedScope,"dvy-VXWzm8wLpZSM1B9dlm7juadIzBecbz9Wh-aHT5GxMCf0BfmyewCcKWu9LU5hX4G3auMLUheeI3UiNbGsDw");
        var decodedExpected = new ExplicitNewImageApproval.Expected(binding,IMAGE,"image/png","091ae3e012ba5f0c1f5eca8ead30d641439c63dc360a2459eabbae3fc8dde3f3",
                scope.signingKeySha256(),expected.parentSigningKeySha256(),expected.parentNotBefore(),expected.parentExpiresAt());
        byte[] realImage = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAFElEQVR4nGP4z8DAAMIM////ZwAAHu8E/KPItPcAAAAASUVORK5CYII=");
        checks.set(0);
        var decoded = ExplicitNewImageApproval.inspectDecodedTarget(decodedEnv,decodedExpected,key,1790000002,
                realImage,FORM,SCALARS,(bound,statement)->{ checks.incrementAndGet(); return false; });
        assertEquals("VERIFIED_NEW_IMAGE_DECODED_TARGET_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY",decoded.state());
        assertEquals(6,checks.get());
        assertFalse(decoded.canReadHistoricalAnswers() || decoded.canTransfer() || decoded.canFinalize() || decoded.canSubmit());
        checks.set(0);
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectDecodedTarget(
                decodedEnv,decodedExpected,key,1790000002,realImage,FORM,SCALARS,
                (bound,statement)->checks.incrementAndGet()==5).state());
        byte[] changed = realImage.clone();
        changed[changed.length-1] ^= 1;
        assertEquals("BLOCKED_NEW_IMAGE_APPROVAL_EVIDENCE",ExplicitNewImageApproval.inspectDecodedTarget(
                decodedEnv,decodedExpected,key,1790000002,changed,FORM,SCALARS,(bound,statement)->false).state());
        // Actual submitted XML bytes are checked against the independently
        // expected values and a second fresh native reconstruction.
        var scalars = java.util.Map.of("/data/name","Alice & Bob");
        var inventory = ExplicitNewImageInventory.compute(binding,IMAGE,"image/png",realImage);
        String data = "<data id=\"household\" version=\"2\"><meta><instanceID>"+binding.reservedInstance()+
                "</instanceID><deprecatedID>"+binding.sourceInstance()+"</deprecatedID></meta>"+
                "<name>Alice &amp; Bob</name><photo>"+inventory.filename()+"</photo></data>";
        byte[] xml = data.getBytes(StandardCharsets.UTF_8);
        checks.set(0);
        var packageProof = ExplicitNewImageXmlPackageProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                realImage,FORM,scalars,xml,(bound,statement)->{ checks.incrementAndGet(); return false; });
        assertNotNull(packageProof);
        assertEquals(12,checks.get());
        assertEquals(310,packageProof.xmlBytes());
        assertEquals("645a44df5269f92052faffcf7cfbbb0168c0a73171d5cfaa7b7f8824bd96806a",packageProof.xmlSha256());
        assertEquals("ae574916dcc8624be6b43b2a71b27abc6f2788f6d2e535cd63dee93ce6a5f6c5",packageProof.referenceSha256());
        assertEquals(xml.length,packageProof.xmlBytes());
        assertEquals(ExplicitNewImageApproval.sha256(xml),packageProof.xmlSha256());
        assertEquals(inventory.inventorySha256(),packageProof.inventorySha256());
        assertEquals(inventory.filename(),packageProof.filename());
        assertEquals(ExplicitNewImageXmlReferenceProfile.commitment(inventory.inventorySha256(),
                ExplicitNewImageApproval.sha256(xml),xml.length),packageProof.referenceSha256());
        assertFalse(packageProof.canTransfer() || packageProof.canFinalize() || packageProof.canSubmit());
        for (String wrong : List.of(
                data.replace(inventory.filename(),"old.jpg"),
                data.replace(inventory.filename(),""),
                data.replace("<photo>","<photo unexpected=\"true\">"),
                data.replace("</photo>","</photo><photo>"+inventory.filename()+"</photo>"),
                data.replace("</data>","<extra>old.jpg</extra></data>"),
                data.replace("Alice &amp; Bob",inventory.filename()),
                data.replace("Alice &amp; Bob","Changed"),
                data.replace(binding.reservedInstance(),binding.sourceInstance()),
                data.replace("version=\"2\"","version=\"3\""),
                data.replace("<data ","<data xmlns=\"urn:unexpected\" "),
                data.replace("<name>","<name><!-- unexpected -->"),
                "<!DOCTYPE data [<!ENTITY injected SYSTEM \"file:///etc/passwd\">]>"+data)) {
            assertNull(ExplicitNewImageXmlPackageProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                    realImage,FORM,scalars,wrong.getBytes(StandardCharsets.UTF_8),(bound,statement)->false));
        }
        assertNull(ExplicitNewImageXmlPackageProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                changed,FORM,scalars,xml,(bound,statement)->false));
        checks.set(0);
        assertNull(ExplicitNewImageXmlPackageProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                realImage,FORM,scalars,xml,(bound,statement)->checks.incrementAndGet()==11));
        assertEquals(11,checks.get());
        byte[] frame=ExplicitNewImageFrozenFrame.encode(decodedExpected.scopeSha256(),inventory.inventorySha256(),
                inventory.fieldPath(),inventory.filename(),inventory.mime(),xml,realImage);
        String packageSha=ExplicitNewImageFrozenFrame.sha(frame);
        assertEquals(886,frame.length);
        assertEquals("622fb1437282de17d3b54bb907d9fa143278bb2aa1ad428cb0b13fcfb17b7957",packageSha);
        assertArrayEquals(frame,ExplicitNewImageFrozenFrame.encode(decodedExpected.scopeSha256(),inventory.inventorySha256(),
                inventory.fieldPath(),inventory.filename(),inventory.mime(),xml,realImage));
        var frozen=ExplicitNewImageXmlPackageProbe.inspectFrozen(decodedEnv,decodedExpected,key,1790000002,
                frame,packageSha,FORM,scalars,(bound,statement)->false);
        assertNotNull(frozen);
        assertEquals(packageSha,frozen.packageSha256());
        assertEquals(frame.length,frozen.packageBytes());
        assertEquals(packageProof,frozen.reference());
        assertFalse(frozen.canTransfer() || frozen.canFinalize() || frozen.canSubmit());
        try(var parts=ExplicitNewImageFrozenFrame.open(frame,decodedExpected.scopeSha256(),inventory.inventorySha256(),packageSha)) {
            assertArrayEquals(xml,parts.xml);
            assertArrayEquals(realImage,parts.image);
        }
        // Cross-platform frozen -> actual multipart wire candidate. Independent
        // length-framed SHA-256 vector, also checked against the existing core.
        String wireSha="7a08bfc6efdb991eade8a244aa8b657b43db9b8abd7b158d81c4cbbd83d310ec";
        var wireBinding=new ProtectedSubmissionCommitment.Binding(binding.project(),binding.actor(),binding.work(),
                binding.source(),binding.target(),binding.attempt(),binding.reservedInstance(),
                RecordWorkService.WorkType.AMENDMENT);
        assertEquals(wireSha,ProtectedSubmissionCommitment.fromFrozenImage(wireBinding,xml,
                inventory.filename(),inventory.mime(),realImage));
        var multipart=new org.springframework.util.LinkedMultiValueMap<String,org.springframework.web.multipart.MultipartFile>();
        var xmlPart=org.mockito.Mockito.spy(new org.springframework.mock.web.MockMultipartFile(
                "xml_submission_file","submission.xml","text/xml",xml));
        var imagePart=org.mockito.Mockito.spy(new org.springframework.mock.web.MockMultipartFile(
                inventory.filename(),inventory.filename(),inventory.mime(),realImage));
        multipart.add("xml_submission_file",xmlPart);
        multipart.add(inventory.filename(),imagePart);
        var wireProof=ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->false);
        assertNotNull(wireProof);
        assertEquals(wireSha,wireProof.wireSha256());
        assertEquals(frozen,wireProof.frozen());
        assertFalse(wireProof.canTransfer() || wireProof.canFinalize() || wireProof.canSubmit());
        org.mockito.Mockito.verify(xmlPart,org.mockito.Mockito.times(1)).getInputStream();
        org.mockito.Mockito.verify(imagePart,org.mockito.Mockito.times(1)).getInputStream();
        assertEquals(wireSha,ProtectedSubmissionCommitment.fromMultipart(wireBinding,multipart));
        // The owned multipart remains exact even after the untrusted input changes.
        var snapshot=ExplicitNewImageWireProbe.qualify(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->false);
        assertNotNull(snapshot);
        var owned=snapshot.parts();
        var ownedImage=owned.getFirst(inventory.filename());
        try(snapshot) {
            multipart.set(inventory.filename(),new org.springframework.mock.web.MockMultipartFile(
                    inventory.filename(),inventory.filename(),inventory.mime(),changed));
            try {
                assertEquals(wireSha,ProtectedSubmissionCommitment.fromMultipart(wireBinding,owned));
                byte[] copy=ownedImage.getBytes();
                copy[0]^=1;
                assertArrayEquals(realImage,ownedImage.getBytes());
                assertThrows(UnsupportedOperationException.class,()->owned.clear());
                assertThrows(UnsupportedOperationException.class,()->owned.get(inventory.filename()).clear());
            } finally { multipart.set(inventory.filename(),imagePart); }
        }
        assertThrows(IllegalStateException.class,snapshot::parts);
        assertThrows(IllegalStateException.class,ownedImage::getInputStream);

        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,"0".repeat(64),FORM,scalars,multipart,(bound,statement)->false));
        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                "0".repeat(64),wireSha,FORM,scalars,multipart,(bound,statement)->false));
        checks.set(0);
        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->checks.incrementAndGet()==11));
        multipart.add(inventory.filename(),imagePart);
        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->false));
        multipart.set(inventory.filename(),new org.springframework.mock.web.MockMultipartFile(
                inventory.filename(),inventory.filename(),"image/jpeg",realImage));
        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->false));
        multipart.set(inventory.filename(),new org.springframework.mock.web.MockMultipartFile(
                inventory.filename(),"wrong.png",inventory.mime(),realImage));
        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->false));
        multipart.set(inventory.filename(),new org.springframework.mock.web.MockMultipartFile(
                inventory.filename(),inventory.filename(),inventory.mime(),changed));
        assertNull(ExplicitNewImageWireProbe.inspect(decodedEnv,decodedExpected,key,1790000002,
                packageSha,wireSha,FORM,scalars,multipart,(bound,statement)->false));
        var wrongAttempt=new ProtectedSubmissionCommitment.Binding(binding.project(),binding.actor(),binding.work(),
                binding.source(),binding.target(),UUID.randomUUID(),binding.reservedInstance(),RecordWorkService.WorkType.AMENDMENT);
        assertNotEquals(wireSha,ProtectedSubmissionCommitment.fromFrozenImage(wrongAttempt,xml,
                inventory.filename(),inventory.mime(),realImage));
        byte[] corruptedFrame=frame.clone(); corruptedFrame[corruptedFrame.length-1]^=1;
        for(byte[] badFrame: List.of(corruptedFrame,java.util.Arrays.copyOf(frame,frame.length+1),
                java.util.Arrays.copyOf(frame,frame.length-1))) {
            assertNull(ExplicitNewImageXmlPackageProbe.inspectFrozen(decodedEnv,decodedExpected,key,1790000002,
                    badFrame,ExplicitNewImageFrozenFrame.sha(badFrame),FORM,scalars,(bound,statement)->false));
        }
        assertNull(ExplicitNewImageXmlPackageProbe.inspectFrozen(decodedEnv,decodedExpected,key,1790000002,
                frame,"0".repeat(64),FORM,scalars,(bound,statement)->false));
        // A correctly framed but substituted payload is independently rejected.
        byte[] switched=ExplicitNewImageFrozenFrame.encode(decodedExpected.scopeSha256(),inventory.inventorySha256(),
                inventory.fieldPath(),inventory.filename(),inventory.mime(),xml,changed);
        assertNull(ExplicitNewImageXmlPackageProbe.inspectFrozen(decodedEnv,decodedExpected,key,1790000002,
                switched,ExplicitNewImageFrozenFrame.sha(switched),FORM,scalars,(bound,statement)->false));
        byte[] stale=ExplicitNewImageFrozenFrame.encode(decodedExpected.scopeSha256(),inventory.inventorySha256(),
                inventory.fieldPath(),inventory.filename(),inventory.mime(),data.replace("Alice &amp; Bob","Changed")
                        .getBytes(StandardCharsets.UTF_8),realImage);
        assertNull(ExplicitNewImageXmlPackageProbe.inspectFrozen(decodedEnv,decodedExpected,key,1790000002,
                stale,ExplicitNewImageFrozenFrame.sha(stale),FORM,scalars,(bound,statement)->false));
        checks.set(0);
        assertNull(ExplicitNewImageXmlPackageProbe.inspectFrozen(decodedEnv,decodedExpected,key,1790000002,
                frame,packageSha,FORM,scalars,(bound,statement)->checks.incrementAndGet()==11));
        assertEquals(11,checks.get());
    }
}
