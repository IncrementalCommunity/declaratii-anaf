/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.mirror;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/**
 * lib/catalog.xml: every file of the ANAF mirror, read and written with the JDK's own XML support.
 *
 * <pre>
 * &lt;catalog synced="2026-12-06T15:28:48Z" origin="https://static.anaf.ro/"&gt;
 *   &lt;about&gt;...&lt;/about&gt;
 *   &lt;integrator versiune="1.4.18.3.3"/&gt;
 *   &lt;current&gt;
 *     &lt;form name="D300" versiuneJ="J12.0.1" versiuneP="P9.0.0" validator="static/10/Anaf/update5/D300_27/D300Validator.jar" .../&gt;
 *   &lt;/current&gt;
 *   &lt;files&gt;
 *     &lt;file path="static/10/..." sha256="..." size="..." lastModified="..." firstSeen="..." status="ok" ...&gt;
 *       &lt;source&gt;manifest:update5&lt;/source&gt;
 *       &lt;label&gt;soft A&lt;/label&gt;
 *       &lt;copy path="history/..." sha256="..." size="..." replacedOn="..." source="anaf"/&gt;
 *     &lt;/file&gt;
 *   &lt;/files&gt;
 * &lt;/catalog&gt;
 * </pre>
 *
 * A file's address is origin + path, and its bytes are lib/path. A copy is an earlier version of that URL kept in
 * lib/history after ANAF overwrote it.
 */
public final class Catalog {

    public static final String ORIGIN = "https://static.anaf.ro/";
    public static final String FILE_NAME = "catalog.xml";

    /** One mirrored URL. */
    public static class FileEntry {
        public String path, firstSeen, sha256, lastChanged, lastModified, status, lastChecked;
        public Long size;
        public Integer httpStatus;
        public final TreeSet<String> sources = new TreeSet<>();
        public final TreeSet<String> labels = new TreeSet<>();
        public final List<Copy> copies = new ArrayList<>();

        public String url() {
            return ORIGIN + path;
        }
    }

    /** An earlier copy of a URL, kept in lib/history. */
    public record Copy(String path, String sha256, long size, String lastModified, String replacedOn, String source) {
    }

    /** A form of the current update5 manifest. */
    public record CurrentForm(String name, String versiuneJ, String versiuneP, String validator, String pdf, String history) {
    }

    public String about = "Mirror of static.anaf.ro for DUKIntegrator. Each file below is lib/<path> and "
            + "https://static.anaf.ro/<path>; earlier copies ANAF overwrote are kept in lib/history. "
            + "Written by ./gradlew updateFromANAF.";
    public String synced;
    public String integratorVersion;
    public final Map<String, CurrentForm> current = new TreeMap<>();
    public final List<FileEntry> files = new ArrayList<>();

    // ---------------------------------------------------------------- read

    public static Catalog read(File f) throws IOException {
        Catalog c = new Catalog();
        Document doc;
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setExpandEntityReferences(false);
            doc = dbf.newDocumentBuilder().parse(f);
        } catch (Exception e) {
            throw new IOException("Cannot read " + f + ": " + e.getMessage(), e);
        }
        Element root = doc.getDocumentElement();
        c.synced = attr(root, "synced");
        for (Element e : children(root)) {
            switch (e.getTagName()) {
                case "about" -> c.about = e.getTextContent().trim();
                case "integrator" -> c.integratorVersion = attr(e, "versiune");
                case "current" -> {
                    for (Element form : children(e)) {
                        CurrentForm cf = new CurrentForm(attr(form, "name"), attr(form, "versiuneJ"), attr(form, "versiuneP"),
                                attr(form, "validator"), attr(form, "pdf"), attr(form, "history"));
                        c.current.put(cf.name(), cf);
                    }
                }
                case "files" -> {
                    for (Element fe : children(e)) c.files.add(readFile(fe));
                }
                default -> {
                }
            }
        }
        return c;
    }

    private static FileEntry readFile(Element e) {
        FileEntry f = new FileEntry();
        f.path = attr(e, "path");
        f.sha256 = attr(e, "sha256");
        f.size = attr(e, "size") == null ? null : Long.parseLong(attr(e, "size"));
        f.lastModified = attr(e, "lastModified");
        f.firstSeen = attr(e, "firstSeen");
        f.lastChanged = attr(e, "lastChanged");
        f.lastChecked = attr(e, "lastChecked");
        f.status = attr(e, "status");
        f.httpStatus = attr(e, "httpStatus") == null ? null : Integer.parseInt(attr(e, "httpStatus"));
        for (Element c : children(e)) {
            switch (c.getTagName()) {
                case "source" -> f.sources.add(c.getTextContent());
                case "label" -> f.labels.add(c.getTextContent());
                case "copy" -> f.copies.add(new Copy(attr(c, "path"), attr(c, "sha256"),
                        attr(c, "size") == null ? 0L : Long.parseLong(attr(c, "size")), attr(c, "lastModified"),
                        attr(c, "replacedOn"), attr(c, "source")));
                default -> {
                }
            }
        }
        return f;
    }

    private static String attr(Element e, String name) {
        return e.hasAttribute(name) ? e.getAttribute(name) : null;
    }

    private static List<Element> children(Element e) {
        List<Element> out = new ArrayList<>();
        NodeList nl = e.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) if (nl.item(i).getNodeType() == Node.ELEMENT_NODE) out.add((Element) nl.item(i));
        return out;
    }

    // ---------------------------------------------------------------- write

    /** Writes the catalog, files sorted by path, one element per line where possible, so git diffs stay small. */
    public void write(File f) throws IOException {
        StringBuilder x = new StringBuilder(4 << 20);
        x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        x.append("<catalog");
        attr(x, "synced", synced);
        attr(x, "origin", ORIGIN);
        x.append(">\n");
        x.append("  <about>").append(esc(about)).append("</about>\n");
        if (integratorVersion != null) {
            x.append("  <integrator");
            attr(x, "versiune", integratorVersion);
            x.append("/>\n");
        }
        x.append("  <current>\n");
        for (CurrentForm cf : current.values()) {
            x.append("    <form");
            attr(x, "name", cf.name());
            attr(x, "versiuneJ", cf.versiuneJ());
            attr(x, "versiuneP", cf.versiuneP());
            attr(x, "validator", cf.validator());
            attr(x, "pdf", cf.pdf());
            attr(x, "history", cf.history());
            x.append("/>\n");
        }
        x.append("  </current>\n");
        x.append("  <files>\n");
        List<FileEntry> sorted = new ArrayList<>(files);
        sorted.sort(Comparator.comparing(e -> e.path.toLowerCase(Locale.ROOT)));
        for (FileEntry e : sorted) {
            x.append("    <file");
            attr(x, "path", e.path);
            attr(x, "sha256", e.sha256);
            attr(x, "size", e.size == null ? null : e.size.toString());
            attr(x, "lastModified", e.lastModified);
            attr(x, "firstSeen", e.firstSeen);
            attr(x, "lastChanged", e.lastChanged);
            attr(x, "lastChecked", e.lastChecked);
            attr(x, "status", e.status);
            attr(x, "httpStatus", e.httpStatus == null ? null : e.httpStatus.toString());
            if (e.sources.isEmpty() && e.labels.isEmpty() && e.copies.isEmpty()) {
                x.append("/>\n");
                continue;
            }
            x.append(">\n");
            for (String s : e.sources) x.append("      <source>").append(esc(s)).append("</source>\n");
            for (String l : e.labels) x.append("      <label>").append(esc(l)).append("</label>\n");
            for (Copy c : e.copies) {
                x.append("      <copy");
                attr(x, "path", c.path());
                attr(x, "sha256", c.sha256());
                attr(x, "size", Long.toString(c.size()));
                attr(x, "lastModified", c.lastModified());
                attr(x, "replacedOn", c.replacedOn());
                attr(x, "source", c.source());
                x.append("/>\n");
            }
            x.append("    </file>\n");
        }
        x.append("  </files>\n");
        x.append("</catalog>\n");
        File tmp = new File(f.getPath() + ".tmp");
        Files.writeString(tmp.toPath(), x, StandardCharsets.UTF_8);
        Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void attr(StringBuilder x, String name, String value) {
        if (value == null) return;
        x.append(' ').append(name).append("=\"").append(esc(value)).append('"');
    }

    private static String esc(String s) {
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\n' -> out.append("&#10;");
                case '\r' -> out.append("&#13;");
                case '\t' -> out.append("&#9;");
                default -> {
                    if (c < 0x20) continue;   // not allowed in XML 1.0
                    out.append(c);
                }
            }
        }
        return out.toString();
    }
}
