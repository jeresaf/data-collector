package org.odk.platform.service;

import org.springframework.util.MultiValueMap;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.CollectionUtils;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Map;

/**
 * Candidate bridge between independently pinned frozen native bytes and the
 * protected U08 wire commitment. No endpoint, database write, sender or
 * admission decision. Each input part is read once into a bounded snapshot;
 * future persistence must use those same qualified bytes, not re-read the
 * request. The existing XML-only production/rehearsal gate remains unchanged.
 */
final class ExplicitNewImageWireProbe {
    private ExplicitNewImageWireProbe() {}
    record Evidence(String wireSha256, ExplicitNewImageXmlPackageProbe.FrozenEvidence frozen) {
        boolean canTransfer() { return false; }
        boolean canFinalize() { return false; }
        boolean canSubmit() { return false; }
    }

    static Evidence inspect(ExplicitNewImageApproval.Envelope envelope, ExplicitNewImageApproval.Expected expected,
                            PublicKey key, long now, String expectedPackageSha, String expectedWireSha,
                            String targetXForm, Map<String,String> expectedScalars,
                            MultiValueMap<String, MultipartFile> files, ExplicitNewImageApproval.CurrentVeto veto) {
        try(var snapshot=qualify(envelope,expected,key,now,expectedPackageSha,expectedWireSha,
                targetXForm,expectedScalars,files,veto)) {
            return snapshot==null ? null : snapshot.evidence();
        }
    }

    /**
     * Single-threaded scoped ownership of the exact qualified multipart bytes.
     * Not admission authority. A future authenticated writer must independently
     * consult the live parent/key/approval provider in its own transaction.
     * The adapters never refer back to the untrusted request.
     */
    static QualifiedSnapshot qualify(ExplicitNewImageApproval.Envelope envelope, ExplicitNewImageApproval.Expected expected,
                            PublicKey key, long now, String expectedPackageSha, String expectedWireSha,
                            String targetXForm, Map<String,String> expectedScalars,
                            MultiValueMap<String, MultipartFile> files, ExplicitNewImageApproval.CurrentVeto veto) {
        byte[] xml=null, image=null, frame=null;
        try {
            require(expectedWireSha!=null && expectedWireSha.matches("[0-9a-f]{64}") &&
                    files!=null && files.size()==2);
            final String xmlName="xml_submission_file";
            var binding=expected.binding();
            var xmlFile=single(files,xmlName);
            require(xmlName.equals(xmlFile.getName()) && "submission.xml".equals(xmlFile.getOriginalFilename()) &&
                    "text/xml".equals(xmlFile.getContentType()));
            xml=read(xmlFile,1,ExplicitNewImageFrozenFrame.MAX_XML);
            String mediaName=files.keySet().stream().filter(name->!xmlName.equals(name)).findFirst().orElseThrow();
            var imageFile=single(files,mediaName);
            require(mediaName.equals(imageFile.getName()) && mediaName.equals(imageFile.getOriginalFilename()) &&
                    expected.mime().equals(imageFile.getContentType()));
            image=read(imageFile,12,ExplicitNewImageFrozenFrame.MAX_IMAGE);
            var inventory=ExplicitNewImageInventory.compute(binding,expected.path(),expected.mime(),image);
            require(mediaName.equals(inventory.filename()) &&
                    inventory.inventorySha256().equals(envelope.scope().inventorySha256()));
            frame=ExplicitNewImageFrozenFrame.encode(expected.scopeSha256(),inventory.inventorySha256(),
                    inventory.fieldPath(),inventory.filename(),inventory.mime(),xml,image);
            var protectedBinding=new ProtectedSubmissionCommitment.Binding(binding.project(),binding.actor(),binding.work(),
                    binding.source(),binding.target(),binding.attempt(),binding.reservedInstance(),
                    RecordWorkService.WorkType.AMENDMENT);
            String wire=ProtectedSubmissionCommitment.fromFrozenImage(protectedBinding,xml,mediaName,expected.mime(),image);
            require(wire.equals(expectedWireSha));
            var proof=ExplicitNewImageXmlPackageProbe.inspectFrozen(envelope,expected,key,now,frame,
                    expectedPackageSha,targetXForm,expectedScalars,veto);
            require(proof!=null && !proof.canSubmit());
            var result=new QualifiedSnapshot(new Evidence(wire,proof),expected,inventory,mediaName,inventory.mime(),xml,image);
            xml=null; image=null;
            return result;
        } catch(Exception rejected) {
            return null;
        } finally {
            if(xml!=null) Arrays.fill(xml,(byte)0);
            if(image!=null) Arrays.fill(image,(byte)0);
            if(frame!=null) Arrays.fill(frame,(byte)0);
        }
    }

    static final class QualifiedSnapshot implements AutoCloseable {
        private final Evidence evidence;
        private final ExplicitNewImageApproval.Expected expected;
        private final ExplicitNewImageInventory.Evidence inventory;
        private final byte[] xml,image;
        private final MultiValueMap<String,MultipartFile> parts;
        private boolean closed;
        private QualifiedSnapshot(Evidence evidence,ExplicitNewImageApproval.Expected expected,
                                  ExplicitNewImageInventory.Evidence inventory,String name,String mime,byte[] xml,byte[] image) {
            this.evidence=evidence;
            this.expected=expected;
            this.inventory=inventory;
            this.xml=xml;
            this.image=image;
            var map=new LinkedMultiValueMap<String,MultipartFile>();
            map.put("xml_submission_file",java.util.List.of(new OwnedPart("xml_submission_file","submission.xml","text/xml",xml)));
            map.put(name,java.util.List.of(new OwnedPart(name,name,mime,image)));
            parts=CollectionUtils.unmodifiableMultiValueMap(map);
        }
        Evidence evidence() { checkOpen(); return evidence; }
        MultiValueMap<String,MultipartFile> parts() { checkOpen(); return parts; }
        // Pin both independently reserved identifiers and already qualified
        // metadata before closing the owned snapshot. Generic completion
        // reconciliation does not prove V2 receipt consumption.
        ExplicitNewImageCompletionProfile.Pin completionPin(java.util.UUID form,java.util.UUID clientRequest) {
            checkOpen();
            var b=expected.binding();
            var c=new ExplicitNewImageCompletionProfile.Context(b.project().toString(),b.actor().toString(),
                    b.work().toString(),b.source().toString(),b.target().toString(),b.receipt().toString(),
                    b.attempt().toString(),b.sourceInstance(),b.reservedInstance(),b.targetXFormSha256(),
                    b.envelopeSha256(),b.signatureSha256(),b.revisionSha256(),form.toString(),clientRequest.toString());
            var frozen=evidence.frozen();
            var reference=frozen.reference();
            return new ExplicitNewImageCompletionProfile.Pin(c,expected.scopeSha256(),inventory.inventorySha256(),
                    reference.referenceSha256(),frozen.packageSha256(),evidence.wireSha256(),inventory.fieldPath(),
                    reference.xmlBytes(),reference.xmlSha256(),new ExplicitNewImageCompletionProfile.Media(
                            inventory.filename(),inventory.mime(),inventory.bytes(),inventory.sha256()));
        }
        private void checkOpen() { if(closed) throw new IllegalStateException("Qualified snapshot closed"); }
        @Override public void close() {
            if(!closed) {
                closed=true;
                Arrays.fill(xml,(byte)0);
                Arrays.fill(image,(byte)0);
            }
        }
        @Override public String toString() { return "QualifiedSnapshot[redacted]"; }

        private final class OwnedPart implements MultipartFile {
            private final String name,filename,mime;
            private final byte[] bytes;
            private OwnedPart(String name,String filename,String mime,byte[] bytes) {
                this.name=name; this.filename=filename; this.mime=mime; this.bytes=bytes;
            }
            @Override public String getName() { checkOpen(); return name; }
            @Override public String getOriginalFilename() { checkOpen(); return filename; }
            @Override public String getContentType() { checkOpen(); return mime; }
            @Override public long getSize() { checkOpen(); return bytes.length; }
            @Override public boolean isEmpty() { return getSize()==0; }
            @Override public byte[] getBytes() { checkOpen(); return bytes.clone(); }
            @Override public java.io.InputStream getInputStream() {
                checkOpen();
                return new java.io.ByteArrayInputStream(bytes);
            }
            @Override public void transferTo(java.io.File file) throws IOException {
                throw new IOException("Qualified snapshot cannot be exported to a file");
            }
            @Override public void transferTo(java.nio.file.Path file) throws IOException {
                throw new IOException("Qualified snapshot cannot be exported to a file");
            }
            @Override public String toString() { return "QualifiedPart[redacted]"; }
        }
    }

    private static MultipartFile single(MultiValueMap<String,MultipartFile> files,String name) {
        var parts=files.get(name);
        require(parts!=null && parts.size()==1 && parts.get(0)!=null);
        return parts.get(0);
    }
    private static byte[] read(MultipartFile file,int minimum,int maximum) throws IOException {
        long size=file.getSize();
        require(size>=minimum && size<=maximum);
        byte[] bytes=null;
        try {
            try(var input=file.getInputStream()) { bytes=input.readNBytes((int)size+1); }
            require(bytes.length==size);
            byte[] result=bytes;
            bytes=null;
            return result;
        } finally {
            if(bytes!=null) Arrays.fill(bytes,(byte)0);
        }
    }
    private static void require(boolean value) {
        if(!value) throw new IllegalArgumentException("Inexact frozen multipart candidate");
    }
}
