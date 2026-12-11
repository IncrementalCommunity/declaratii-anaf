/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDXFAResource;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ANAF's smart PDFs (soft A) for forms without a Java validator (Z015, Z017...) are Adobe XFA forms whose own script
 * (fnXML) builds the declaration's XML from the fields when the person presses "Validare". That script says which
 * field gives which XML attribute (form1.sB.den11 -> adresa_B1). Read backwards, it lets us fill the form from the
 * attributes: the result is ANAF's own PDF with the fields already completed, to open in Adobe Reader, validate,
 * attach what it asks for and file. Nothing of ANAF's form is changed but its data (an incremental update, so the
 * Reader rights of the original PDF stay valid).
 */
final class SmartPdf {

    /** One field of the form: its path under form1, the XML attribute it feeds, its kind, caption and choices. */
    record Field(String path, String attribute, String kind, String caption, List<String> choices, String group, String repeat) {
    }

    private static final String APPEND = "xml\\s*(?:\\+=|=\\s*xml\\s*\\+)\\s*\"";
    private static final Pattern ATTR = Pattern.compile(APPEND + "\\s*(\\w+)=\\\\\"\"\\s*\\+\\s*(.*)");
    private static final Pattern ELEMENT = Pattern.compile(APPEND + "(?:\\\\[nt]|\\s)*<(\\w+)");
    private static final Pattern LOOP = Pattern.compile("^(?:var\\s+)?(\\w+)\\s*=\\s*([A-Za-z_][\\w.]*?)\\.all\\.item\\(");
    private static final Pattern ASSIGN = Pattern.compile("^(?:var\\s+)?(\\w+)\\s*=\\s*([A-Za-z_][\\w.]*?)(?:\\.(?:rawValue|editValue|formattedValue))?$");
    private static final Pattern INLINE = Pattern.compile("([A-Za-z_]\\w*(?:\\.\\w+)+?)\\.(?:rawValue|editValue|formattedValue)");
    private static final java.util.Set<String> NOT_FIELDS = java.util.Set.of("xfa", "this", "event", "test", "app", "util", "Math", "String", "verif1", "xml", "var1", "var2", "v1", "v2");

    private SmartPdf() {
    }

    /** The newest smart PDF (soft A) the mirror has for the form. */
    static File pdfOf(String form) {
        String newest = FormRegistry.get().pdfOnlyForms().get(form);
        if (newest != null) {
            File f = FormRegistry.get().file(newest);
            if (f != null) return f;
        }
        for (Object d : FormRegistry.get().documents(form)) {
            JsonObject o = (JsonObject) d;
            String name = o.optString("name").toLowerCase(Locale.ROOT);
            if (o.optString("kind").equals("softA") && name.endsWith(".pdf") && !name.contains("anexa") && !name.startsWith("structura")) {
                File f = FormRegistry.get().file(o.optString("path").replaceFirst("^/anaf/", ""));
                if (f != null) return f;
            }
        }
        throw new IllegalArgumentException("Nu gasesc PDF-ul inteligent pentru " + form);
    }

    /** The form's fields that feed an XML attribute, from the PDF's own fnXML script and its template. */
    static List<Field> fields(File pdf) throws IOException {
        Document dom = xfa(pdf);
        // block comments hold dead code in several ANAF forms (Z05's Nrinreg, Z11's telefon)
        String script = scripts(dom).replaceAll("(?m)^\\s*//.*$", "").replaceAll("(?ms)^\\s*/\\*.*?\\*/", "");
        // walk the XML-building script statement by statement. An assignment names a field (var1 = form1.sB.den11,
        // var1 = b1.cif after var b1 = Sub2) or a repeated subform (b = form1.sD.motivul.all.item(i)); an
        // xml += " attr=\"" + ... names the attribute it feeds, from var1 or a field read inline (form1.final.an_r.rawValue)
        record Raw(String path, String group, String repeat) {
        }
        Map<String, Raw> attrOf = new LinkedHashMap<>();
        Map<String, String> alias = new HashMap<>();
        String loop = null, element = null;
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        Map<String, String> where = new HashMap<>();
        for (String line : script.split("\\R")) {
            String code = line.strip();
            if (code.startsWith("//")) continue;
            for (String piece : code.split(";")) {
                String st = piece.strip().replaceFirst("^(?:if\\s*\\(.*?\\)\\s*|else\\s+|\\{\\s*|\\}\\s*)+", "").strip();
                Matcher m;
                if ((m = LOOP.matcher(st)).find()) {
                    String path = resolve(dom, m.group(2), alias, where);
                    if (path != null) {
                        alias.put(m.group(1), path);
                        loop = path;
                    }
                    continue;
                }
                if ((m = ELEMENT.matcher(st)).find()) element = m.group(1);
                if ((m = ASSIGN.matcher(st)).find() && !m.group(2).matches("\\d.*|true|false|null|new")) {
                    String path = resolve(dom, m.group(2), alias, where);
                    if (path != null) {
                        alias.put(m.group(1), path);
                        if (m.group(1).matches("var\\d") && find(dom, path) != null) seen.add(path);
                    } else alias.remove(m.group(1));
                    continue;
                }
                if ((m = ATTR.matcher(st)).find()) {
                    String expr = m.group(2), path = null;
                    Matcher in = INLINE.matcher(expr);
                    while (path == null && in.find()) if (!in.group(1).startsWith("var1") && !in.group(1).startsWith("v1")) path = resolve(dom, in.group(1), alias, where);
                    boolean literal = expr.matches("(?s)\"[^\"]{1,3}\".*");
                    if (path == null && (expr.matches("(?s).*\\b(?:var1|v1)\\b.*") || literal && piece.matches("(?s)\\s*if\\s*\\(.*\\bvar1\\.rawValue.*"))) path = alias.get("var1");
                    // a constant written when another attribute's field is filled (Z07: d_rec="0" if an_r) is not that field's
                    String field = path;
                    if (literal && field != null && attrOf.values().stream().anyMatch(r -> r.path().equals(field))) continue;
                    if (path == null || find(dom, path) == null) continue;
                    boolean repeated = loop != null && element != null && path.startsWith(loop + ".");
                    String key = repeated ? element + "." + m.group(1) : m.group(1);
                    attrOf.putIfAbsent(key, new Raw(path, repeated ? element : null, repeated ? loop : null));
                }
            }
        }
        // fields the script reads but combines into another attribute (Z017: sH.check5 + sH.check6 -> bifa_auto): filled by path
        java.util.Set<String> mapped = new java.util.HashSet<>();
        for (Raw r : attrOf.values()) mapped.add(r.path());
        for (String path : seen) if (!mapped.contains(path) && find(dom, path) != null) attrOf.putIfAbsent(path, new Raw(path, null, null));
        List<Field> out = new ArrayList<>();
        for (Map.Entry<String, Raw> e : attrOf.entrySet()) {
            String path = e.getValue().path();
            Element field = find(dom, path);
            String kind = "text", caption = "";
            List<String> choices = new ArrayList<>();
            if (field != null) {
                kind = kindOf(field);
                caption = text(firstDesc(field, "caption"));
                Element items = firstDesc(field, "items");
                if (items != null && !field.getLocalName().equals("exclGroup")) for (Node n = items.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element el) choices.add(el.getTextContent().trim());
                if (field.getLocalName().equals("exclGroup")) {
                    NodeList fs = field.getElementsByTagNameNS("*", "field");
                    for (int i = 0; i < fs.getLength(); i++) {
                        Element f = (Element) fs.item(i);
                        Element it = firstDesc(f, "items");
                        String on = it == null ? "" : it.getFirstChild() == null ? "" : text(firstChildEl(it));
                        choices.add(on + " = " + text(firstDesc(f, "caption")));
                    }
                }
            }
            String attr = e.getValue().group() != null ? e.getKey().substring(e.getKey().indexOf('.') + 1) : e.getKey();
            out.add(new Field(path, attr, kind, caption.replaceAll("\\s+", " ").trim(), choices, e.getValue().group(), e.getValue().repeat()));
        }
        return out;
    }

    /**
     * ANAF's PDF with the fields filled: values by XML attribute (as the annex names them) or, for fields the script
     * combines, by field path (sH.check5). Dates as zz.ll.aaaa or aaaa-ll-zz. Returns the PDF bytes and the names it
     * could not place.
     */
    static byte[] fill(File pdf, Map<String, Object> values, List<String> unplaced) throws Exception {
        List<Field> fields = fields(pdf);
        Map<String, Field> byAttr = new LinkedHashMap<>(), byPath = new LinkedHashMap<>();
        Map<String, Map<String, Field>> groups = new LinkedHashMap<>();
        for (Field f : fields) {
            if (f.group() != null) groups.computeIfAbsent(f.group(), k -> new LinkedHashMap<>()).putIfAbsent(f.attribute(), f);
            else byAttr.putIfAbsent(f.attribute(), f);
            byPath.put(f.path(), f);
        }
        Document data = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Element root = data.createElement(rootName(xfa(pdf)));
        data.appendChild(root);
        for (Map.Entry<String, Object> v : values.entrySet()) {
            if (v.getValue() instanceof List<?> rows) {
                Map<String, Field> group = groups.get(v.getKey());
                if (group == null) {
                    unplaced.add(v.getKey());
                    continue;
                }
                String repeat = group.values().iterator().next().repeat();
                int i = 0;
                for (Object row : rows) {
                    if (!(row instanceof Map<?, ?> cells)) continue;
                    Element instance = instance(data, root, repeat, i++);
                    for (Map.Entry<?, ?> c : cells.entrySet()) {
                        Field f = group.get(String.valueOf(c.getKey()));
                        String rel = f != null ? f.path().substring(repeat.length() + 1) : String.valueOf(c.getKey());
                        if (f == null && !c.getKey().toString().contains(".") && !byPath.containsKey(repeat + "." + rel)) {
                            unplaced.add(v.getKey() + "." + c.getKey());
                            continue;
                        }
                        put(data, instance, rel, value(f != null ? f : byPath.get(repeat + "." + rel), String.valueOf(c.getValue())));
                    }
                }
                continue;
            }
            Field f = byAttr.get(v.getKey());
            String path = f != null ? f.path() : byPath.containsKey(v.getKey()) || v.getKey().contains(".") ? v.getKey() : null;
            if (path == null) {
                unplaced.add(v.getKey());
                continue;
            }
            Field info = f != null ? f : byPath.get(path);
            put(data, root, path, value(info, String.valueOf(v.getValue())));
        }
        String xml = "<xfa:datasets xmlns:xfa=\"http://www.xfa.org/schema/xfa-data/1.0/\"><xfa:data>" + serialize(root) + "</xfa:data></xfa:datasets>";
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDAcroForm acro = doc.getDocumentCatalog().getAcroForm();
            if (acro == null) throw new IOException(pdf.getName() + " nu are formular AcroForm");
            COSDictionary af = acro.getCOSObject();
            COSBase xfaItem = af.getItem(COSName.XFA);
            COSBase xfaVal = af.getDictionaryObject(COSName.XFA);
            if (!(xfaVal instanceof COSArray packets)) throw new IOException("XFA-ul PDF-ului nu este impartit pe pachete");
            COSStream stream = doc.getDocument().createCOSStream();
            try (OutputStream os = stream.createOutputStream(COSName.FLATE_DECODE)) {
                os.write(xml.getBytes(StandardCharsets.UTF_8));
            }
            int at = -1;
            for (int i = 0; i + 1 < packets.size(); i += 2) {
                String name = packets.getObject(i) instanceof COSString s ? s.getString() : packets.getObject(i).toString();
                if (name.equals("datasets")) {
                    packets.remove(i + 1);
                    packets.remove(i);
                    i -= 2;
                    continue;
                }
                if (name.equals("template")) at = i + 2;
            }
            if (at < 0) at = Math.max(0, packets.size() - 2);
            packets.add(at, new COSString("datasets"));
            packets.add(at + 1, stream);
            // an incremental update: mark changed objects so Reader rights stay valid
            stream.setNeedToBeUpdated(true);
            packets.setNeedToBeUpdated(true);
            if (xfaItem instanceof COSObject xfaObj) {
                xfaObj.setNeedToBeUpdated(true);
            } else {
                af.setNeedToBeUpdated(true);
                if (doc.getDocumentCatalog().getCOSObject().getItem(COSName.ACRO_FORM) instanceof COSObject afObj) {
                    afObj.setNeedToBeUpdated(true);
                } else {
                    doc.getDocumentCatalog().getCOSObject().setNeedToBeUpdated(true);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.saveIncremental(out);
            return out.toByteArray();
        }
    }

    private static String serialize(Element e) throws Exception {
        javax.xml.transform.Transformer t = javax.xml.transform.TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(javax.xml.transform.OutputKeys.OMIT_XML_DECLARATION, "yes");
        java.io.StringWriter w = new java.io.StringWriter();
        t.transform(new javax.xml.transform.dom.DOMSource(e), new javax.xml.transform.stream.StreamResult(w));
        return w.toString();
    }

    /** A date as the XFA date field keeps it (aaaa-ll-zz); a drop-down value as the matching choice. */
    private static String value(Field f, String v) {
        String s = v.trim();
        if (f != null && f.kind().equals("date")) {
            Matcher d = Pattern.compile("(\\d{1,2})[./-](\\d{1,2})[./-](\\d{4})").matcher(s);
            if (d.matches()) s = d.group(3) + "-" + pad(d.group(2)) + "-" + pad(d.group(1));
        }
        if (f != null && f.kind().equals("choice") && !f.choices().isEmpty()) {
            for (String c : f.choices()) if (c.equals(s)) return c;
            for (String c : f.choices()) if (c.toUpperCase(Locale.ROOT).startsWith(s.toUpperCase(Locale.ROOT))) return c;
            for (String c : f.choices()) if (c.toUpperCase(Locale.ROOT).contains(s.toUpperCase(Locale.ROOT))) return c;
        }
        return s;
    }

    private static String pad(String s) {
        return s.length() == 1 ? "0" + s : s;
    }

    /** The i-th instance of a repeated subform (sD.motivul): the parents once, the last part repeated. */
    private static Element instance(Document data, Element root, String repeat, int i) {
        int dot = repeat.lastIndexOf('.');
        Element parent = root;
        if (dot > 0) {
            put(data, root, repeat.substring(0, dot), null);
            for (String part : repeat.substring(0, dot).split("\\.")) parent = child(parent, part);
        }
        String name = repeat.substring(dot + 1);
        List<Element> existing = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element el && el.getTagName().equals(name)) existing.add(el);
        while (existing.size() <= i) {
            Element e = data.createElement(name);
            parent.appendChild(e);
            existing.add(e);
        }
        return existing.get(i);
    }

    private static Element child(Element at, String part) {
        for (Node n = at.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element el && el.getTagName().equals(part)) return el;
        return null;
    }

    private static void put(Document data, Element root, String path, String value) {
        Element at = root;
        for (String part : path.split("\\.")) {
            Element next = null;
            for (Node n = at.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (next == null && n instanceof Element el && el.getTagName().equals(part)) next = el;
            }
            if (next == null) {
                next = data.createElement(part);
                at.appendChild(next);
            }
            at = next;
        }
        if (value != null) at.setTextContent(value);
    }

    // ------------------------------------------------------------- reading the XFA template

    private static Document xfa(File pdf) throws IOException {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDAcroForm acro = doc.getDocumentCatalog().getAcroForm();
            PDXFAResource xfa = acro == null ? null : acro.getXFA();
            if (xfa == null) throw new IllegalArgumentException(pdf.getName() + " nu este un formular XFA (PDF inteligent ANAF)");
            return xfa.getDocument();
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private static String scripts(Document dom) {
        StringBuilder b = new StringBuilder();
        NodeList s = dom.getElementsByTagNameNS("*", "script");
        for (int i = 0; i < s.getLength(); i++) b.append(s.item(i).getTextContent()).append('\n');
        return b.toString();
    }

    /** The form's root subform: form1 in most ANAF forms, TopmostSubform in the Z0x ones. */
    private static String rootName(Document dom) {
        NodeList ts = dom.getElementsByTagNameNS("*", "template");
        for (int i = 0; i < ts.getLength(); i++)
            for (Node n = ts.item(i).getFirstChild(); n != null; n = n.getNextSibling())
                if (n instanceof Element el && el.getLocalName().equals("subform") && !el.getAttribute("name").isEmpty()) return el.getAttribute("name");
        return "form1";
    }

    /** A script's reference (form1.sB.den11, b1.cif, Sub2.inf0) as a path under form1, or null if it is not a field's. */
    private static String resolve(Document dom, String expr, Map<String, String> alias, Map<String, String> where) {
        String[] parts = expr.replaceFirst("\\.rawValue$", "").split("\\.");
        String first = parts[0], base;
        String top = rootName(dom);
        if (first.equals(top)) base = "";
        else if (alias.containsKey(first)) base = alias.get(first);
        else if (NOT_FIELDS.contains(first) || parts.length > 1 && List.of("all", "length", "instanceManager").contains(parts[1])) return null;
        else base = where.computeIfAbsent(first, n -> {
            String p = pathOf(dom, n);
            return p == null ? "" : p;
        });
        if (base.isEmpty() && !first.equals(top) && !alias.containsKey(first)) return null;
        StringBuilder b = new StringBuilder(base);
        for (int i = 1; i < parts.length; i++) {
            if (List.of("all", "item", "rawValue", "length", "presence").contains(parts[i])) return null;
            if (b.length() > 0) b.append('.');
            b.append(parts[i]);
        }
        String path = b.toString();
        return path.isEmpty() ? null : path;
    }

    /** The path under form1 of the first container with this name, unnamed subforms skipped. */
    private static String pathOf(Document dom, String name) {
        NodeList ts = dom.getElementsByTagNameNS("*", "template");
        for (int i = 0; i < ts.getLength(); i++) {
            Element form1 = named((Element) ts.item(i), rootName(dom));
            if (form1 == null) continue;
            String p = search(form1, name, "");
            if (p != null) return p;
        }
        return null;
    }

    private static String search(Element parent, String name, String prefix) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element el)) continue;
            if (!List.of("subform", "field", "exclGroup", "subformSet", "area").contains(el.getLocalName())) continue;
            String own = el.getAttribute("name");
            String path = own.isEmpty() || el.getLocalName().equals("subformSet") || el.getLocalName().equals("area") ? prefix : (prefix.isEmpty() ? own : prefix + "." + own);
            if (name.equals(own)) return path;
            String inner = search(el, name, path);
            if (inner != null) return inner;
        }
        return null;
    }

    /** The field (or exclusion group) at the SOM path under form1: each part a named child, unnamed subforms skipped. */
    private static Element find(Document dom, String path) {
        // the config packet has a <template> of its own: the form's is the one holding subforms
        Element at = null;
        NodeList ts = dom.getElementsByTagNameNS("*", "template");
        for (int i = 0; i < ts.getLength() && at == null; i++) at = named((Element) ts.item(i), rootName(dom));
        for (String part : path.split("\\.")) {
            if (at == null) return null;
            at = named(at, part);
        }
        return at;
    }

    /** The first descendant container with this name, looking through unnamed subforms but not into named ones. */
    private static Element named(Element parent, String name) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element el)) continue;
            String tag = el.getLocalName();
            if (!List.of("subform", "field", "exclGroup", "subformSet", "area", "pageSet", "pageArea").contains(tag)) continue;
            if (name.equals(el.getAttribute("name"))) return el;
            if (el.getAttribute("name").isEmpty() || tag.equals("subformSet") || tag.equals("area")) {
                Element inner = named(el, name);
                if (inner != null) return inner;
            }
        }
        return null;
    }

    private static String kindOf(Element field) {
        if (field.getLocalName().equals("exclGroup")) return "choice-group";
        Element ui = firstDesc(field, "ui");
        if (ui == null) return "text";
        for (Node n = ui.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element el) {
                return switch (el.getLocalName()) {
                    case "dateTimeEdit" -> "date";
                    case "checkButton" -> "check";
                    case "choiceList" -> "choice";
                    case "numericEdit" -> "number";
                    default -> "text";
                };
            }
        }
        return "text";
    }

    private static Element firstDesc(Element e, String local) {
        if (e == null) return null;
        NodeList l = e.getElementsByTagNameNS("*", local);
        return l.getLength() == 0 ? null : (Element) l.item(0);
    }

    private static Element firstChildEl(Element e) {
        for (Node n = e.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element el) return el;
        return null;
    }

    private static String text(Node n) {
        return n == null ? "" : n.getTextContent().replaceAll("\\s+", " ").trim();
    }

    static String describe(String form, List<Field> fields) {
        StringBuilder b = new StringBuilder("Campurile PDF-ului inteligent " + form + " (atribut XML <- camp; tip; eticheta; valori). Bifele: 1 = bifat, 0 = nebifat; grupurile de optiuni: numarul optiunii; datele: zz.ll.aaaa; listele: codul (de exemplu DE).\n");
        String lastGroup = null;
        for (Field f : fields) {
            if (f.group() != null && !f.group().equals(lastGroup)) b.append("Lista repetata ").append(f.group()).append(" (randuri in ").append(f.repeat()).append("), dati-o ca \"").append(f.group()).append("\": [{atribut: valoare}, ...]:\n");
            lastGroup = f.group();
            b.append(f.group() != null ? "  - " : "- ").append(f.attribute()).append(" <- ").append(f.path()).append("; ").append(f.kind());
            if (!f.caption().isEmpty()) b.append("; ").append(f.caption().length() > 90 ? f.caption().substring(0, 90) + "…" : f.caption());
            if (!f.choices().isEmpty()) {
                List<String> c = f.choices().size() > 12 ? f.choices().subList(0, 12) : f.choices();
                b.append("; valori: ").append(String.join(" | ", c)).append(f.choices().size() > 12 ? " | … (" + f.choices().size() + ")" : "");
            }
            b.append('\n');
        }
        return b.toString();
    }
}
