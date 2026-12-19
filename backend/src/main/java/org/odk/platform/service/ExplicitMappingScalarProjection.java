package org.odk.platform.service;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Internal, pure projection primitive. It is NOT an authorization check.
 * Do not call from any endpoint until operational consent, custody, transaction
 * and native validation gates are qualified. No source XML or values in errors.
 */
final class ExplicitMappingScalarProjection {
    private ExplicitMappingScalarProjection() { }

    static Map<String, String> project(String sourceXml,
            ExplicitMappingAuthorizationEnvelope.Scope scope) {
        try {
            if (sourceXml == null || sourceXml.isBlank() || sourceXml.length() > 8_388_608 ||
                    scope == null || !HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(sourceXml.getBytes(StandardCharsets.UTF_8)))
                            .equals(scope.identity().sourceXmlSha256()))
                throw rejected();
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "100");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/elementAttributeLimit", "100");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            var root = builder.parse(new InputSource(new StringReader(sourceXml))).getDocumentElement();
            var projected = new LinkedHashMap<String, String>();
            for (var rule : scope.manifest().rules()) {
                Element leaf = resolve(root, rule.sourcePath());
                if (leaf.hasAttributes()) throw rejected();
                StringBuilder value = new StringBuilder();
                for (Node child = leaf.getFirstChild(); child != null; child = child.getNextSibling()) {
                    if (child.getNodeType() != Node.TEXT_NODE && child.getNodeType() != Node.CDATA_SECTION_NODE)
                        throw rejected();
                    value.append(child.getNodeValue());
                    if (value.length() > 16_384) throw rejected();
                }
                String scalar = value.toString();
                validate(scalar, rule.type());
                projected.put(rule.targetPath(), scalar);
            }
            return Collections.unmodifiableMap(projected);
        } catch (Exception failure) {
            throw rejected();
        }
    }

    private static Element resolve(Element root, String path) {
        String[] segments = path.substring(1).split("/");
        if (!segments[0].equals(root.getLocalName())) throw rejected();
        Element current = root;
        for (int i = 1; i < segments.length; i++) {
            Element found = null;
            for (Node child = current.getFirstChild(); child != null; child = child.getNextSibling()) {
                if (child instanceof Element candidate && segments[i].equals(candidate.getLocalName())) {
                    if (found != null || !Objects.equals(root.getNamespaceURI(), candidate.getNamespaceURI()))
                        throw rejected();
                    found = candidate;
                }
            }
            if (found == null) throw rejected();
            current = found;
        }
        return current;
    }

    private static void validate(String value, ExplicitMappingManifest.ScalarType type) {
        if (value.isBlank()) throw rejected();
        switch (type) {
            case TEXT -> { }
            case INTEGER -> {
                if (!value.matches("-?(0|[1-9][0-9]{0,9})")) throw rejected();
                Integer.parseInt(value);
            }
            case DECIMAL -> {
                if (value.length()>128 || !value.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?") ||
                        !Double.isFinite(Double.parseDouble(value))) throw rejected();
            }
            case DATE -> {
                if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || LocalDate.parse(value).getYear()<1)
                    throw rejected();
            }
        }
    }

    private static IllegalArgumentException rejected() {
        return new IllegalArgumentException("Restricted scalar projection rejected");
    }
}
