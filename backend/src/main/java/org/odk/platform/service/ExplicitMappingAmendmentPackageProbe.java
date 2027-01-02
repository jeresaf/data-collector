package org.odk.platform.service;

import org.javarosa.core.model.Constants;
import org.javarosa.core.model.data.StringData;
import org.javarosa.core.model.instance.TreeElement;
import org.javarosa.form.api.FormEntryController;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Narrow XML-only amendment package gate matching the current Android
 * text/integer working-copy rehearsal. Rebuild a fresh native model from
 * submitted mapped values; compare exact structure, unmapped defaults and
 * amendment identifiers. No source values or XML are returned or persisted.
 * This is not evidence of the actual editor history or operational acceptance.
 */
final class ExplicitMappingAmendmentPackageProbe {
    private ExplicitMappingAmendmentPackageProbe() {}

    static boolean accepts(String targetXForm, String submitted,
            ExplicitMappingAuthorizationEnvelope.Scope scope, String instanceId) {
        try {
            var id = scope.identity();
            require(targetXForm != null && targetXForm.length() <= 8_388_608 &&
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(targetXForm.getBytes(StandardCharsets.UTF_8))).equals(id.targetXFormSha256()));
            require(instanceId != null && !instanceId.equals(id.sourceInstanceId()));
            var root = parse(submitted);
            var rules = new LinkedHashMap<String, ExplicitMappingManifest.ScalarType>();
            var values = new LinkedHashMap<String, String>();
            for (var rule : scope.manifest().rules()) {
                require(rule.type() == ExplicitMappingManifest.ScalarType.TEXT ||
                        rule.type() == ExplicitMappingManifest.ScalarType.INTEGER);
                rules.put(rule.targetPath(), rule.type());
                String value = leaf(resolve(root, rule.targetPath()));
                require(!value.isBlank() && value.length() <= 16_384);
                if (rule.type() == ExplicitMappingManifest.ScalarType.INTEGER) {
                    require(value.matches("-?(0|[1-9][0-9]{0,9})"));
                    require(Integer.toString(Integer.parseInt(value)).equals(value));
                }
                values.put(rule.targetPath(), value);
            }
            String rootPath = "/" + root.getLocalName();
            require(instanceId.equals(leaf(resolve(root, rootPath + "/meta/instanceID"))) &&
                    id.sourceInstanceId().equals(leaf(resolve(root, rootPath + "/meta/deprecatedID"))));
            var form = FormDefinition.createNew(targetXForm, id.targetFormVersionId().toString());
            require(form.getFormDef().getSubmissionProfile() == null ||
                    form.getFormDef().getSubmissionProfile().getRef() == null);
            var nativeRoot = form.getInstance().getRoot();
            require(nativeRoot.getName().equals(root.getLocalName()));
            require(nativeRoot.getChildMultiplicity("meta") == 1);
            var meta = Objects.requireNonNull(nativeRoot.getChild("meta", 0));
            require(meta.getChildMultiplicity("instanceID") == 1);
            var reserved = Objects.requireNonNull(meta.getChild("instanceID", 0));
            var original = meta.getChild("deprecatedID", 0);
            if (original == null) {
                original = new TreeElement("deprecatedID", 0);
                original.setDataType(Constants.DATATYPE_TEXT);
                meta.addChild(original);
            }
            require(meta.getNumChildren() == 2 &&
                    meta.getChildMultiplicity("deprecatedID") == 1);
            normalizeMetadataLeaf(reserved);
            normalizeMetadataLeaf(original);
            form.setInstanceId(instanceId);
            original.setAnswer(new StringData(id.sourceInstanceId()));

            var applied = new HashSet<String>();
            boolean ended = false;
            for (int step = 0; step < 10_000; step++) {
                int event = form.stepToNextEvent();
                if (event == FormEntryController.EVENT_END_OF_FORM) { ended = true; break; }
                if (event != FormEntryController.EVENT_QUESTION) continue;
                var prompt = Objects.requireNonNull(form.getCurrentPrompt());
                String path = prompt.getIndex().getReference().toString(false);
                if (!rules.containsKey(path)) continue;
                require(applied.add(path) && !form.isCurrentReadOnly());
                var type = rules.get(path);
                require(form.getCurrentDataType() == (type == ExplicitMappingManifest.ScalarType.TEXT
                        ? Constants.DATATYPE_TEXT : Constants.DATATYPE_INTEGER));
                var answer = type == ExplicitMappingManifest.ScalarType.TEXT
                        ? new StringData(values.get(path)) : form.parseAnswer(values.get(path));
                require(answer != null && form.answerQuestion(answer) == FormEntryController.ANSWER_OK);
            }
            require(ended && applied.equals(values.keySet()) && form.validate().isValid());
            // Compare the independent native output, not a restored client tree
            // (which could silently discard unknown or duplicated nodes).
            var reconstructed = parse(form.serializeDraft());
            compare(reconstructed, root, 0, new int[]{0});
            return true;
        } catch (Exception rejected) {
            return false;
        }
    }

    // JavaRosa 4.3.2 leaves an unbound instance leaf as DATATYPE_NULL.
    // Normalize only protocol-owned, scalar, unbound metadata; never coerce
    // a mapped question or overwrite a conflicting declared native type.
    private static void normalizeMetadataLeaf(TreeElement leaf) {
        require(leaf.isLeaf() && leaf.getNumChildren() == 0 &&
                (leaf.getDataType() == Constants.DATATYPE_NULL ||
                 leaf.getDataType() == Constants.DATATYPE_TEXT));
        leaf.setDataType(Constants.DATATYPE_TEXT);
    }

    private static Element parse(String xml) throws Exception {
        require(xml != null && !xml.isBlank() && xml.length() <= 8_388_608);
        var factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "20");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        return builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
    }

    private static Element resolve(Element root, String path) {
        String[] segments = path.substring(1).split("/");
        require(segments[0].equals(root.getLocalName()));
        Element current = root;
        for (int i = 1; i < segments.length; i++) {
            Element found = null;
            for (Node n = current.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e && segments[i].equals(e.getLocalName())) {
                    require(found == null && e.getNamespaceURI() == null);
                    found = e;
                }
            }
            current = Objects.requireNonNull(found);
        }
        return current;
    }

    private static String leaf(Element e) {
        require(e.getNamespaceURI() == null && e.getAttributes().getLength() == 0);
        var result = new StringBuilder();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            require(n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE);
            result.append(n.getNodeValue());
            require(result.length() <= 16_384);
        }
        return result.toString();
    }

    private static Map<String, Element> children(Element e) {
        var result = new LinkedHashMap<String, Element>();
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element child) {
                require(result.putIfAbsent(child.getLocalName(), child) == null);
            } else {
                require((n.getNodeType() == Node.TEXT_NODE || n.getNodeType() == Node.CDATA_SECTION_NODE));
            }
        }
        return result;
    }

    private static void compare(Element expected, Element actual, int depth, int[] count) {
        require(++count[0] <= 10_000 && depth <= 12 &&
                expected.getNamespaceURI() == null && actual.getNamespaceURI() == null &&
                expected.getLocalName().equals(actual.getLocalName()));
        if (depth == 0) {
            for (String name : new String[]{"id", "version"})
                require(expected.hasAttribute(name) && actual.hasAttribute(name) &&
                        expected.getAttribute(name).equals(actual.getAttribute(name)));
            for (Element e : new Element[]{expected, actual}) {
                for (int i=0; i<e.getAttributes().getLength(); i++) {
                    var attr = e.getAttributes().item(i);
                    require(XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI()) ||
                            (attr.getNamespaceURI() == null &&
                            (attr.getNodeName().equals("id") || attr.getNodeName().equals("version"))));
                }
            }
        } else {
            require(expected.getAttributes().getLength()==0 && actual.getAttributes().getLength()==0);
        }
        var a = children(expected);
        var b = children(actual);
        require(a.keySet().equals(b.keySet()));
        if (a.isEmpty()) {
            require(leaf(expected).equals(leaf(actual)));
        } else {
            for (Element e : new Element[]{expected, actual})
                for (Node n=e.getFirstChild(); n!=null; n=n.getNextSibling())
                    if (!(n instanceof Element)) require(n.getNodeValue().isBlank());
            for (String name : a.keySet()) compare(a.get(name), b.get(name), depth+1, count);
        }
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalArgumentException("Amendment package rejected");
    }
}
