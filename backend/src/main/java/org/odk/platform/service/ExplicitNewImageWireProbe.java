package org.odk.platform.service;

import org.springframework.util.MultiValueMap;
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
            return new Evidence(wire,proof);
        } catch(Exception rejected) {
            return null;
        } finally {
            if(xml!=null) Arrays.fill(xml,(byte)0);
            if(image!=null) Arrays.fill(image,(byte)0);
            if(frame!=null) Arrays.fill(frame,(byte)0);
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
