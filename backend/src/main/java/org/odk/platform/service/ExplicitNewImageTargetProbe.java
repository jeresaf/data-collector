package org.odk.platform.service;

import org.javarosa.core.model.Constants;
import org.javarosa.core.model.instance.TreeElement;
import org.javarosa.form.api.FormEntryController;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Independent static + JavaRosa candidate check for one blank direct target
 * image question. No historical XML or attachments, file handles, editor,
 * write capability or production authorization is introduced.
 */
final class ExplicitNewImageTargetProbe {
    private ExplicitNewImageTargetProbe() {}
    static boolean accepts(String targetXForm, String expectedTargetHash, UUID targetVersion,
                           String imagePath, Set<String> scalarPaths) {
        try {
            require(targetXForm != null && targetXForm.length() > 0 && targetXForm.length() <= 524288 &&
                    expectedTargetHash != null && expectedTargetHash.equals(
                        ExplicitNewImageApproval.sha256(targetXForm.getBytes(StandardCharsets.UTF_8))) &&
                    targetVersion != null && !targetVersion.equals(new UUID(0,0)));
            require(!targetXForm.toLowerCase(java.util.Locale.ROOT).contains("<!doctype") &&
                    !targetXForm.toLowerCase(java.util.Locale.ROOT).contains("<!entity"));
            Set<String> expectedScalars = Set.copyOf(scalarPaths);
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "20");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/elementAttributeLimit", "100");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            builder.setEntityResolver((p,s)->{ throw new IllegalArgumentException("External entities forbidden"); });
            var doc = builder.parse(new InputSource(new StringReader(targetXForm)));
            require(ExplicitNewImageStaticProfile.accepts(doc,imagePath,expectedScalars));

            // Independent fresh native model; never restore an old submission.
            var form = FormDefinition.createNew(targetXForm,targetVersion.toString());
            require(form.getFormDef().getSubmissionProfile() == null ||
                    form.getFormDef().getSubmissionProfile().getRef() == null);
            var image = resolve(form.getInstance().getRoot(),imagePath);
            require(image.isLeaf() && image.getDataType() == Constants.DATATYPE_BINARY && image.getValue() == null);
            var encounteredScalars = new HashSet<String>();
            boolean imageSeen = false;
            for (int steps=0; steps<10000; steps++) {
                int event = form.stepToNextEvent();
                if (event == FormEntryController.EVENT_END_OF_FORM)
                    return imageSeen && encounteredScalars.equals(expectedScalars) && image.getValue() == null;
                if (event != FormEntryController.EVENT_QUESTION) continue;
                var prompt = form.getCurrentPrompt();
                require(prompt != null);
                String path = prompt.getIndex().getReference().toString(false);
                if (imagePath.equals(path)) {
                    require(!imageSeen && !form.isCurrentReadOnly() &&
                            form.getCurrentControlType() == Constants.CONTROL_IMAGE_CHOOSE &&
                            form.getCurrentDataType() == Constants.DATATYPE_BINARY &&
                            prompt.getQuestion().getDynamicChoices() == null &&
                            "image/*".equals(form.getCurrentMediaType()));
                    imageSeen = true;
                } else if (expectedScalars.contains(path)) {
                    require(!form.isCurrentReadOnly() && encounteredScalars.add(path) &&
                            form.getCurrentDataType() != Constants.DATATYPE_BINARY);
                }
            }
            return false;
        } catch (Exception rejected) {
            return false;
        }
    }

    private static TreeElement resolve(TreeElement node, String path) {
        String[] parts = path.substring(1).split("/");
        require(node != null && node.getName().equals(parts[0]));
        for (int i=1; i<parts.length; i++) {
            require(node.getChildMultiplicity(parts[i]) == 1);
            node = node.getChild(parts[i],0);
            require(node != null);
        }
        return node;
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("New image target not qualified");
    }
}
