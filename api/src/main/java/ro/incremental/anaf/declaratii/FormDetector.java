/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.StringReader;
import java.util.Collection;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells which ANAF form an XML is, from its root element.
 *
 * ANAF's schemas name the form in the target namespace: mfp:anaf:dgti:d300:declaratie:v12 is D300,
 * mfp:anaf:dgti:s1002:declaratie:v12 is S1002, and mfp:anaf:dgti:declaratie_unica:declaratie:v7 is D112.
 * When the namespace says nothing (some balance sheets use mfp:anaf:dgti:xsd:...), the root element does:
 * declaratie300 is D300, Bilant1002 is S1002, D406 is D406.
 */
public final class FormDetector {

    public static final class Detection {
        public final String form;       // null when nothing matched a known form
        public final String by;         // "namespace" or "root"
        public final String namespace;
        public final String root;

        Detection(String form, String by, String namespace, String root) {
            this.form = form;
            this.by = by;
            this.namespace = namespace;
            this.root = root;
        }
    }

    private static final Pattern NAMESPACE = Pattern.compile("^mfp:anaf:dgti:([a-z0-9_]+):declaratie:v\\d+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROOT_DECLARATIE = Pattern.compile("^declarati[ae]([A-Za-z]?\\d+[A-Za-z]?)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROOT_BILANT = Pattern.compile("^bilant(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ROOT_FORM = Pattern.compile("^([A-Za-z]{1,3}\\d+[A-Za-z]?)$");

    private FormDetector() {
    }

    public static Detection detect(String xml, Collection<String> knownForms) {
        String namespace = null, root = null;
        try {
            XMLInputFactory f = XMLInputFactory.newFactory();
            f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            XMLStreamReader r = f.createXMLStreamReader(new StringReader(xml));
            while (r.hasNext()) {
                if (r.next() == XMLStreamConstants.START_ELEMENT) {
                    namespace = r.getNamespaceURI();
                    root = r.getLocalName();
                    break;
                }
            }
            r.close();
        } catch (Exception ignored) {
            // not XML, or broken before the root element: nothing to go on
        }

        if (namespace != null) {
            Matcher m = NAMESPACE.matcher(namespace.trim());
            if (m.matches()) {
                String token = m.group(1).toLowerCase(Locale.ROOT);
                String form = token.equals("declaratie_unica") ? "D112" : known(token, knownForms);
                if (form != null) return new Detection(form, "namespace", namespace, root);
            }
        }
        if (root != null) {
            Matcher m = ROOT_DECLARATIE.matcher(root);
            String form = null;
            if (m.matches()) {
                String id = m.group(1);
                form = known(Character.isDigit(id.charAt(0)) ? "d" + id : id, knownForms);
            }
            if (form == null && (m = ROOT_BILANT.matcher(root)).matches()) form = known("s" + m.group(1), knownForms);
            if (form == null && ROOT_FORM.matcher(root).matches()) form = known(root, knownForms);
            if (form == null && root.equalsIgnoreCase("declaratieUnica")) form = "D112";
            if (form != null) return new Detection(form, "root", namespace, root);
        }
        return new Detection(null, null, namespace, root);
    }

    private static String known(String candidate, Collection<String> knownForms) {
        for (String f : knownForms) {
            if (f.equalsIgnoreCase(candidate)) return f;
        }
        return null;
    }
}
