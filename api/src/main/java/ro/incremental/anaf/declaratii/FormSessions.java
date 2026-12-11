/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

/**
 * A form an assistant works on, from the first question to the receipt. A session is opened when the work starts and
 * kept in the archive's database, so it can wait for days (an address still missing) while other forms are made, and
 * the SPV page shows it with its state:
 *   draft      being filled in; "notes" says what is still missing
 *   validated  the XML passed ANAF's validator and the PDF exists; the person may sign it or send it
 *   signed     the PDF was signed with the certificate on the card
 *   sent       filed with ANAF; the proof of the upload is kept
 *
 * The files are in the documents folder (Folders), all under the session's name: name.xml, name.pdf,
 * name-semnat.pdf, and the folder "name" with the papers the form is drawn from (the rental contract for C168, the
 * proofs of income for D212) and, after filing, the proof.
 */
final class FormSessions {
    static final String DRAFT = "draft", VALIDATED = "validated", SIGNED = "signed", SENT = "sent";

    /** data: title, notes, report, xml, pdf, signed, proof (file names in the documents folder), sent_by, sent_at, upload_index, receipt. */
    record Session(String id, String form, String cif, String name, String status, String createdAt, String updatedAt, JsonObject data) {
        JsonObject json() {
            JsonObject o = new JsonObject();
            o.put("id", id);
            o.put("form", form);
            o.put("cif", cif);
            o.put("name", name);
            o.put("status", status);
            o.put("createdAt", createdAt);
            o.put("updatedAt", updatedAt);
            for (var e : data.entrySet()) o.putIfAbsent(e.getKey(), e.getValue());
            return o;
        }

        Session with(String status) {
            return new Session(id, form, cif, name, status, createdAt, now(), data);
        }

        Session withCif(String cif) {
            return new Session(id, form, cif, name, status, createdAt, updatedAt, data);
        }
    }

    private FormSessions() {
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    static List<Session> list() throws Exception {
        return Archive.store().sessions();
    }

    /** By id, or by name. */
    static Session find(String idOrName) throws Exception {
        if (idOrName == null || idOrName.isBlank()) return null;
        for (Session s : list()) if (s.id().equals(idOrName.trim()) || s.name().equalsIgnoreCase(idOrName.trim())) return s;
        return null;
    }

    static Session need(String idOrName) throws Exception {
        Session s = find(idOrName);
        if (s == null) throw new IllegalArgumentException("Nu exista sesiunea " + idOrName + " (vedeti form_session_list)");
        return s;
    }

    /** Opens a session: its record, and the folder for the papers. The name is made unique among sessions and files. */
    static Session open(String form, String name, String cif, String title, String notes) throws Exception {
        form = form.trim().toUpperCase(Locale.ROOT);
        if (!form.matches("[A-Z0-9_]{1,20}")) throw new IllegalArgumentException("Formular nepermis: " + form);
        String base = name == null || name.isBlank() ? form + "_" + LocalDate.now() : name.trim().replaceAll("(?i)\\.(pdf|xml)$", "");
        base = base.replaceAll("[^A-Za-z0-9._ -]", "_");
        if (base.startsWith(".")) base = "_" + base.substring(1);
        Path dir = McpServer.outputDir();
        String unique = base;
        for (int i = 2; find(unique) != null || Files.exists(dir.resolve(unique)) || Files.exists(dir.resolve(unique + ".pdf")) || Files.exists(dir.resolve(unique + ".xml")); i++) {
            unique = base + "_" + i;
        }
        Files.createDirectories(dir.resolve(unique));
        JsonObject data = new JsonObject();
        if (title != null && !title.isBlank()) data.put("title", title.trim());
        if (notes != null && !notes.isBlank()) data.put("notes", notes.trim());
        String id = Long.toHexString(Double.doubleToLongBits(Math.random())).substring(4, 12);
        Session s = new Session(id, form, digits(cif), unique, DRAFT, now(), now(), data);
        Archive.store().saveSession(s);
        return s;
    }

    private static String digits(String cif) {
        return cif == null || cif.isBlank() ? null : cif.replaceAll("(?i)^RO", "").replaceAll("\\s", "");
    }

    /** The folder with the papers the form is drawn from. */
    static Path folder(Session s) throws IOException {
        Path p = McpServer.outputDir().resolve(s.name());
        Files.createDirectories(p);
        return p;
    }

    /** One of the session's files (xml, pdf, signed, proof), or null when it does not exist. */
    static Path file(Session s, String kind) throws IOException {
        String name = s.data().optString(kind);
        if (name.isBlank()) return null;
        Path dir = McpServer.outputDir().toRealPath();
        Path p = dir.resolve(name).normalize();
        return p.startsWith(dir) && Files.isRegularFile(p) ? p : null;
    }

    /** What is known and what is missing, as the assistant words it; the XML so far, when there is one. */
    static Session update(Session s, String title, String notes, String cif, String xml) throws Exception {
        if (s.status().equals(SENT)) throw new IllegalArgumentException("Sesiunea " + s.name() + " a fost deja trimisa la ANAF");
        if (title != null && !title.isBlank()) s.data().put("title", title.trim());
        if (notes != null) s.data().put("notes", notes.trim());
        if (cif != null && !cif.isBlank()) s = s.withCif(digits(cif));
        if (xml != null && !xml.isBlank()) {
            Files.writeString(McpServer.outputDir().resolve(s.name() + ".xml"), xml, StandardCharsets.UTF_8);
            s.data().put("xml", s.name() + ".xml");
            // a changed XML is no longer the one that was validated or signed
            s.data().remove("pdf");
            s.data().remove("signed");
            s.data().remove("report");
            s = s.with(DRAFT);
        }
        s = s.with(s.status());
        Archive.store().saveSession(s);
        return s;
    }

    /** The form passed the validator: its PDF and XML are written under the session's name. */
    static Session built(Session s, byte[] pdf, String xml, String report, String cif) throws Exception {
        Path dir = McpServer.outputDir();
        Files.write(dir.resolve(s.name() + ".pdf"), pdf);
        s.data().put("pdf", s.name() + ".pdf");
        if (xml != null) {
            Files.writeString(dir.resolve(s.name() + ".xml"), xml, StandardCharsets.UTF_8);
            s.data().put("xml", s.name() + ".xml");
        }
        Files.deleteIfExists(dir.resolve(s.name() + "-semnat.pdf"));
        s.data().remove("signed");
        s.data().remove("notes");
        s.data().put("report", report == null ? "" : report);
        if (s.cif() == null && cif != null) s = s.withCif(digits(cif));
        s = s.with(VALIDATED);
        Archive.store().saveSession(s);
        return s;
    }

    /** The validator refused the form: the session stays a draft, with the XML tried and the reason. */
    static void refused(Session s, String xml, String report) {
        try {
            update(s, null, "Validatorul a respins formularul:\n" + report, null, xml);
        } catch (Exception e) {
            // the refusal itself is what the assistant is told
        }
    }

    /**
     * Signs the session's PDF with the certificate on the card. The PIN is the one in the PIN file, else typed in a
     * dialog of the app; it never comes through the page. The answer carries "certificates" when the card holds
     * several and none was chosen.
     */
    static JsonObject sign(String id, String certificate) throws Exception {
        Session s = need(id);
        Path pdf = file(s, "pdf");
        JsonObject out = new JsonObject();
        if (pdf == null || s.status().equals(DRAFT)) {
            out.put("error", "Formularul nu este inca validat: nu are PDF");
            return out;
        }
        if (s.status().equals(SENT)) {
            out.put("error", "Formularul a fost deja trimis");
            return out;
        }
        String pin = FolderWatcher.envPin();
        if (pin == null && !SpvSession.headless()) {
            char[] typed = SpvSession.askPin("PIN-ul cardului, pentru semnarea formularului " + s.name() + ":", "easyforme.ro: semnare");
            if (typed == null) {
                out.put("error", "Semnarea a fost anulata");
                return out;
            }
            pin = new String(typed);
        }
        if (pin == null) {
            out.put("error", "Lipseste PIN-ul cardului");
            return out;
        }
        Response r = new SignWebService().signPdf(new ByteArrayInputStream(Files.readAllBytes(pdf)), pin, SignWebService.AUTO,
                certificate == null || certificate.isBlank() ? null : certificate);
        if (r.status != 200 || !(r.entity instanceof byte[] signed)) {
            Object body = r.entity instanceof String text ? JsonParser.parse(text) : r.entity;
            if (body instanceof JsonObject o) {
                out.put("error", o.optString("message"));
                if (o.get("certificates") != null) out.put("certificates", o.get("certificates"));
            } else {
                out.put("error", "Semnarea nu a reusit (" + r.status + ")");
            }
            return out;
        }
        Files.write(McpServer.outputDir().resolve(s.name() + "-semnat.pdf"), signed);
        s.data().put("signed", s.name() + "-semnat.pdf");
        s = s.with(SIGNED);
        Archive.store().saveSession(s);
        return s.json();
    }

    /** One line per session, for the assistant. */
    static String describe(Session s) throws IOException {
        StringBuilder b = new StringBuilder();
        b.append(s.name()).append(" [").append(s.id()).append("] ").append(s.form()).append(", stare: ").append(s.status());
        if (s.cif() != null) b.append(", cod fiscal ").append(s.cif());
        if (!s.data().optString("title").isBlank()) b.append("\n  ").append(s.data().optString("title"));
        if (!s.data().optString("notes").isBlank()) b.append("\n  De completat: ").append(s.data().optString("notes").replace("\n", "\n  "));
        b.append("\n  Folderul cu documente: ").append(folder(s));
        for (String kind : List.of("xml", "pdf", "signed", "proof")) {
            Path f = file(s, kind);
            if (f != null) b.append("\n  ").append(kind).append(": ").append(f);
        }
        return b.toString();
    }
}
