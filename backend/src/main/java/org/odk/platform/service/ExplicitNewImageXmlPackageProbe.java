package org.odk.platform.service;

import org.javarosa.core.model.Constants;
import org.javarosa.core.model.data.StringData;
import org.javarosa.core.model.data.IntegerData;
import org.javarosa.core.model.data.IAnswerData;
import org.javarosa.core.model.instance.TreeElement;
import org.javarosa.form.api.FormEntryController;
import org.w3c.dom.Document;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Evidence-only independent backend reconstruction of one native image
 * reference and exact current scalar values, against submitted XML bytes.
 * No historical instance is loaded, no persistence or endpoint is admitted.
 * Expected scope, scalar values and veto must be independently authenticated.
 */
final class ExplicitNewImageXmlPackageProbe {
    private ExplicitNewImageXmlPackageProbe() {}
    record Evidence(int xmlBytes,String xmlSha256,String inventorySha256,String referenceSha256,String filename) {
        boolean canTransfer() { return false; }
        boolean canFinalize() { return false; }
        boolean canSubmit() { return false; }
    }
    private static final String VERIFIED="VERIFIED_NEW_IMAGE_DECODED_TARGET_SIGNATURE_EVIDENCE_ONLY_NO_AUTHORITY";

    static Evidence inspect(ExplicitNewImageApproval.Envelope envelope,ExplicitNewImageApproval.Expected expected,
                            PublicKey key,long now,byte[] image,String targetXForm,Map<String,String> expectedScalars,
                            byte[] submittedXml,ExplicitNewImageApproval.CurrentVeto veto) {
        if (image==null || image.length<12 || image.length>ExplicitNewImageContentProfile.MAX_BYTES ||
                submittedXml==null || submittedXml.length<1 ||
                submittedXml.length>ExplicitNewImageXmlReferenceProfile.MAX_XML_BYTES) return null;
        byte[] media=image.clone(), xml=submittedXml.clone();
        try {
            Map<String,String> values=Map.copyOf(expectedScalars);
            require(VERIFIED.equals(ExplicitNewImageApproval.inspectDecodedTarget(envelope,expected,key,now,media,
                    targetXForm,values.keySet(),veto).state()));
            var binding=expected.binding();
            var inventory=ExplicitNewImageInventory.compute(binding,expected.path(),expected.mime(),media);
            require(inventory.inventorySha256().equals(envelope.scope().inventorySha256()));
            Document target=parse(targetXForm,524288,20);
            Document actual=parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(xml)).toString(),
                    ExplicitNewImageXmlReferenceProfile.MAX_XML_BYTES,13);
            require(ExplicitNewImageXmlReferenceProfile.accepts(target,actual,inventory.fieldPath(),inventory.filename(),
                    binding.sourceInstance(),binding.reservedInstance(),values));
            // Reconstruct a fresh JavaRosa form independently, enter precisely
            // the one approved filename and mapped values as native answers.
            var nativeForm=FormDefinition.createNew(targetXForm,binding.target().toString());
            require(nativeForm.getFormDef().getSubmissionProfile()==null ||
                    nativeForm.getFormDef().getSubmissionProfile().getRef()==null);
            var root=nativeForm.getInstance().getRoot();
            var metadata=resolve(root,"/"+root.getName()+"/meta");
            setMetadata(metadata,"instanceID",binding.reservedInstance());
            setMetadata(metadata,"deprecatedID",binding.sourceInstance());
            var encountered=new HashSet<String>();
            boolean imageSeen=false, ended=false;
            for (int step=0;step<10000;step++) {
                int event=nativeForm.stepToNextEvent();
                if (event==FormEntryController.EVENT_END_OF_FORM) { ended=true; break; }
                if (event!=FormEntryController.EVENT_QUESTION) continue;
                var prompt=nativeForm.getCurrentPrompt();
                require(prompt!=null);
                String path=prompt.getIndex().getReference().toString(false);
                if (path.equals(inventory.fieldPath())) {
                    require(!imageSeen && !nativeForm.isCurrentReadOnly() && nativeForm.getCurrentDataType()==Constants.DATATYPE_BINARY &&
                            nativeForm.getCurrentControlType()==Constants.CONTROL_IMAGE_CHOOSE &&
                            "image/*".equals(nativeForm.getCurrentMediaType()) &&
                            resolve(root,path).getValue()==null);
                    require(nativeForm.answerQuestion(new StringData(inventory.filename()))==FormEntryController.ANSWER_OK);
                    imageSeen=true;
                } else if (values.containsKey(path)) {
                    require(!nativeForm.isCurrentReadOnly() && encountered.add(path));
                    int type=nativeForm.getCurrentDataType();
                    require(type==Constants.DATATYPE_TEXT || type==Constants.DATATYPE_INTEGER);
                    IAnswerData answer=type==Constants.DATATYPE_TEXT ? new StringData(values.get(path)) :
                            new IntegerData(Integer.parseInt(values.get(path)));
                    require(nativeForm.answerQuestion(answer)==FormEntryController.ANSWER_OK);
                }
            }
            require(ended && imageSeen && encountered.equals(values.keySet()));
            require(inventory.filename().equals(resolve(root,inventory.fieldPath()).getValue().getValue()));
            for (var item:values.entrySet())
                require(item.getValue().equals(resolve(root,item.getKey()).getValue().getValue().toString()));
            String rebuilt=nativeForm.serializeDraft();
            Document reconstructed=parse(rebuilt,ExplicitNewImageXmlReferenceProfile.MAX_XML_BYTES,13);
            require(ExplicitNewImageXmlReferenceProfile.accepts(target,reconstructed,inventory.fieldPath(),inventory.filename(),
                    binding.sourceInstance(),binding.reservedInstance(),values));
            require(VERIFIED.equals(ExplicitNewImageApproval.inspectDecodedTarget(envelope,expected,key,now,media,
                    targetXForm,values.keySet(),veto).state()));
            String xmlHash=ExplicitNewImageApproval.sha256(xml);
            return new Evidence(xml.length,xmlHash,inventory.inventorySha256(),
                    ExplicitNewImageXmlReferenceProfile.commitment(inventory.inventorySha256(),xmlHash,xml.length),
                    inventory.filename());
        } catch (Exception rejected) { return null; }
        finally { Arrays.fill(media,(byte)0); Arrays.fill(xml,(byte)0); }
    }

    private static void setMetadata(TreeElement meta,String name,String value) {
        require(meta.getChildMultiplicity(name)==1);
        var node=meta.getChild(name,0);
        require(node!=null && node.isLeaf() && node.getDataType()==Constants.DATATYPE_TEXT && node.getValue()==null);
        node.setAnswer(new StringData(value));
    }
    private static TreeElement resolve(TreeElement node,String path) {
        String[] names=path.substring(1).split("/");
        require(node!=null && node.getName().equals(names[0]));
        for(int i=1;i<names.length;i++) {
            require(node.getChildMultiplicity(names[i])==1);
            node=node.getChild(names[i],0);
            require(node!=null);
        }
        return node;
    }

    static Document parse(String text,int maximum,int depth) throws Exception {
        require(text!=null && !text.isBlank() && text.length()<=maximum &&
                !text.toLowerCase(java.util.Locale.ROOT).contains("<!doctype") &&
                !text.toLowerCase(java.util.Locale.ROOT).contains("<!entity"));
        var factory=DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd",false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth",Integer.toString(depth));
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/elementAttributeLimit","100");
        var builder=factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        builder.setEntityResolver((p,s)->{ throw new IllegalArgumentException("External entities forbidden"); });
        var result=builder.parse(new InputSource(new StringReader(text)));
        require(result.getDoctype()==null && result.getDocumentElement()!=null &&
                result.getElementsByTagName("*").getLength()<=10000);
        return result;
    }
    private static void require(boolean value) {
        if(!value) throw new IllegalArgumentException("Exact native XML/image reference rejected");
    }
}
