/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Web forms for natural persons (/formular): a page asks the questions, POST /formular/{c168|d212} builds the XML
 * with the same code as the MCP tools, has ANAF's validator check it and answers with the PDF to upload to SPV.
 * Our own forms, not a copy of ANAF's web application: they only produce the same XML and PDF.
 */
final class WebForms {

    private static final String PAGE = Portal.wrap(page(), "/formular");

    private WebForms() {
    }

    private static String page() {
        try (InputStream in = WebForms.class.getResourceAsStream("/formular.html")) {
            return in == null ? "<!DOCTYPE html><p>formular.html lipseste" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "<!DOCTYPE html><p>" + e.getMessage();
        }
    }

    static Response page(Request r) {
        return Response.ok(PAGE, MediaType.TEXT_HTML + ";charset=utf-8").build();
    }

    // ------------------------------------------------------------- the complete D212

    /** The D212 v11 model (d212-v11.json): sections, and for each field its element, kind and options. */
    private static final String D212_MODEL = resource("/d212-v11.json");
    private static final java.util.Map<String, java.util.Map<String, String>> D212_FIELDS = d212Fields();

    /** The about page: who made this and why (about.properties). */
    static Response about(Request r) {
        java.util.Properties p = new java.util.Properties();
        try (InputStream in = WebForms.class.getResourceAsStream("/about.properties")) {
            if (in != null) p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        String name = aboutEsc(p.getProperty("name", "")), contact = aboutEsc(p.getProperty("email", "").trim()), link = aboutEsc(p.getProperty("link", "").trim());
        String version = System.getProperty("jpackage.app-version", "");
        boolean local = AccessFilter.isLoopback(r.remoteAddress());
        String page = """
                <!DOCTYPE html><html lang="ro"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Despre easyforme.app</title><style>
                body { max-width: 760px; }
                pre.config { border: 1px solid var(--line); border-radius: 8px; padding: .7rem .9rem; overflow-x: auto; }
                </style></head><body>
                <h1>easyforme.app</h1>
                <p class="lead">%s</p>
                <p>easyforme.app este cadoul meu pentru micii întreprinzători și contabilii lor: un mod mai simplu de a lucra cu ANAF
                (declarații, SPV, facturi electronice), gratuit și cu sursele la vedere.</p>
                <section><b>%s</b>%s
                <p>Arhitect de soluții cloud, AI și date. Ajut companii să-și construiască strategia de AI și de date și să-și integreze sistemele.</p>
                <p><b>Aplicația e gratuită.</b> Pentru licențiere comercială, consultanță, suport dedicat sau extinderea ei (funcții noi, integrare cu programele firmei) mă puteți angaja.%s</p></section>
                %s
                <p>Ceva nu merge sau lipsește? <a href="https://github.com/IncrementalCommunity/easyforme-app/issues">Raportați o problemă pe GitHub</a>:
                orice problemă raportată face aplicația mai bună pentru toți.</p>
                <p class="muted">Proiect neoficial, fără legătură cu ANAF, oferit „așa cum este”, fără garanții
                (<a href="https://easyforme.ro/termeni">termeni și condiții</a>). Validatoarele și documentația aparțin ANAF.
                <a href="https://easyforme.ro">easyforme.ro</a> · Sursele: <a href="https://github.com/IncrementalCommunity/easyforme-app">github.com/IncrementalCommunity/easyforme-app</a> (AGPL / licență comercială).</p>
                </body></html>
                """.formatted(version.isEmpty() ? "" : "Versiunea " + aboutEsc(version), name,
                contact.isEmpty() ? "" : "<br><a href=\"mailto:" + contact + "\">" + contact + "</a>",
                link.isEmpty() ? "" : " <a href=\"" + link + "\">Programați o discuție cu mine</a>.",
                local ? mcpSection() : "");
        return Portal.html(Portal.wrap(page, "/despre"));
    }

    /** How to connect an assistant (the same as About in the tray): the HTTP address and Claude Desktop's configuration. */
    private static String mcpSection() {
        String config = aboutEsc(Desktop.mcpConfig());
        return """
                <section id="mcp"><h2>Asistent AI (MCP)</h2>
                <p>Un asistent AI se poate conecta la easyforme.app prin MCP (Model Context Protocol) și poate completa împreună cu dumneavoastră
                C168 (înregistrarea contractului de închiriere) și D212 (declarația unică pentru chirii): vă pune întrebări, apoi easyforme.app
                creează, validează și salvează PDF-ul, pe care îl încărcați în SPV.</p>
                <p>Adresa MCP (HTTP, doar pe acest calculator): <code>%s/mcp</code></p>
                <p>Claude Desktop: Settings › Developer › Edit Config, apoi adăugați în <code>claude_desktop_config.json</code>:</p>
                <pre class="config" id="mcpConfig">%s</pre>
                <p><button type="button" onclick="navigator.clipboard.writeText(document.getElementById('mcpConfig').textContent).then(() => this.textContent = 'Copiat')">Copiază configurația</button></p>
                <p class="muted">Documentele create de asistent ajung în <a href="/foldere">folderul „Documente generate de asistent”</a>, pe care îl puteți muta.</p>
                </section>
                """.formatted(Desktop.base(), config);
    }

    /** A value of about.properties as written (name, email, link). */
    static String aboutRaw(String key) {
        java.util.Properties p = new java.util.Properties();
        try (InputStream in = WebForms.class.getResourceAsStream("/about.properties")) {
            if (in != null) p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        return p.getProperty(key, "").trim();
    }

    /** The same, safe inside HTML. */
    static String aboutValue(String key) {
        return aboutEsc(aboutRaw(key));
    }

    private static String aboutEsc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** A text resource of the app (a page), as resource() reads it. */
    static String resourceText(String name) {
        return resource(name);
    }

    private static String resource(String name) {
        try (InputStream in = WebForms.class.getResourceAsStream(name)) {
            return in == null ? "{}" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "{}";
        }
    }

    /** element -> (attribute -> kind) */
    private static java.util.Map<String, java.util.Map<String, String>> d212Fields() {
        java.util.Map<String, java.util.Map<String, String>> out = new java.util.LinkedHashMap<>();
        try {
            JsonObject m = (JsonObject) JsonParser.parse(D212_MODEL);
            for (Object so : (JsonArray) m.get("sections")) {
                JsonObject sec = (JsonObject) so;
                for (Object fo : (JsonArray) sec.get("fields")) {
                    JsonObject f = (JsonObject) fo;
                    out.computeIfAbsent(f.optString("element"), k -> new java.util.LinkedHashMap<>()).put(f.optString("name"), f.optString("kind"));
                }
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("d212-v11.json: " + e);
        }
        out.computeIfAbsent("d212", k -> new java.util.LinkedHashMap<>()).put("totalPlata_A", "auto");
        out.get("d212").put("luna_r", "auto");
        return out;
    }

    private static final String PAGE_212 = Portal.wrap(resource("/formular-d212.html"), "/formular/d212");

    static Response page212(Request r) {
        return Response.ok(PAGE_212, MediaType.TEXT_HTML + ";charset=utf-8").build();
    }

    static Response d212Model(Request r) {
        return Response.ok(D212_MODEL, "application/json;charset=utf-8").build();
    }

    /**
     * POST /formular/d212/complet: field "data" is {d212:{...}, oblig_realizat:{...}, oblig_estimat:{...},
     * cap11:[...], cap12:[...], cap14:[...], coasigurat:[...]} with the attribute values; ?pdf=true answers with the
     * PDF, else with the validator's report as JSON (and the XML built).
     */
    static Response d212Complete(Request r) throws IOException {
        String json = r.isMultipart() ? r.field("data") : new String(r.body(), StandardCharsets.UTF_8);
        if (json == null || json.isBlank()) return FormsWebService.error(400, "Lipsesc datele formularului (campul data)");
        Object parsed = JsonParser.parse(json);
        if (!(parsed instanceof JsonObject data)) return FormsWebService.error(400, "Datele formularului nu sunt un obiect JSON");
        String xml;
        try {
            xml = d212Xml(data);
        } catch (IllegalArgumentException e) {
            return FormsWebService.error(400, e.getMessage());
        }
        boolean pdf = r.flag("pdf");
        FormsWebService.Prepared p = FormsWebService.prepare("D212", null, xml, pdf, null, null);
        if (p.error != null) return p.error;
        try {
            Result res = p.chosen.result;
            if (pdf && res.hasPdf()) {
                return Response.ok(res.pdf(), "application/pdf")
                        .header("Content-Disposition", "attachment; filename=\"D212.pdf\"").header("X-Result-Code", res.resultCode).build();
            }
            JsonObject o = new JsonObject();
            o.put("resultCode", res.resultCode);
            o.put("version", p.chosen.version.id);
            o.put("message", res.message);
            o.put("xml", xml);
            return FormsWebService.json(200, o);
        } finally {
            p.chosen.result.cleanup();
        }
    }

    /** The D212 XML from the form's values: only the attributes the model knows, dates as zz.ll.aaaa, sums computed. */
    static String d212Xml(JsonObject data) {
        JsonObject root = data.get("d212") instanceof JsonObject o ? o : new JsonObject();
        String cnp = root.optString("cif").replaceAll("\\s", "");
        if (!cnp.matches("\\d{13}|\\d{1,10}")) throw new IllegalArgumentException("CNP-ul (cif) lipseste sau nu are 13 cifre");
        int sum = 0;
        for (char c : cnp.toCharArray()) sum += c - '0';
        root.put("totalPlata_A", String.valueOf(sum));   // ANAF's control rule R4
        root.put("luna_r", "12");
        StringBuilder x = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<d212 xmlns=\"mfp:anaf:dgti:d212:declaratie:v11\"");
        x.append(attrs("d212", root, true)).append(">\n");
        element(x, "oblig_realizat", data.get("oblig_realizat"), "  ");
        element(x, "oblig_estimat", data.get("oblig_estimat"), "  ");
        for (String rep : new String[]{"cap11", "cap12", "cap14", "coasigurat"}) {
            for (JsonObject row : list(data.get(rep))) x.append("  <").append(rep).append(attrs(rep, row, !rep.equals("coasigurat"))).append("/>\n");
        }
        return x.append("</d212>\n").toString();
    }

    private static void element(StringBuilder x, String name, Object value, String indent) {
        if (!(value instanceof JsonObject o)) return;
        String a = attrs(name, o, false);
        if (!a.isBlank()) x.append(indent).append("<").append(name).append(a).append("/>\n");
    }

    private static java.util.List<JsonObject> list(Object v) {
        java.util.List<JsonObject> out = new java.util.ArrayList<>();
        if (v instanceof JsonArray arr) for (Object o : arr) if (o instanceof JsonObject j && !j.isEmpty()) out.add(j);
        return out;
    }

    /** checksAlways: unchecked boxes written as 0 (the root's and the income rows' flags are required). */
    private static String attrs(String element, JsonObject values, boolean checksAlways) {
        java.util.Map<String, String> known = D212_FIELDS.getOrDefault(element, java.util.Map.of());
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<String, String> f : known.entrySet()) {
            Object v = values.get(f.getKey());
            String s = v == null ? "" : v.toString().trim();
            if (f.getValue().equals("check")) {
                boolean on = s.equals("1") || s.equalsIgnoreCase("true");
                if (on || checksAlways) s = on ? "1" : "0";
                else s = "";
            }
            if (s.isEmpty() || s.equals("null")) continue;
            if (f.getValue().equals("date") && s.matches("\\d{4}-\\d{2}-\\d{2}")) s = s.substring(8, 10) + "." + s.substring(5, 7) + "." + s.substring(0, 4);
            if (f.getValue().equals("number")) s = s.replace(" ", "").replace(".", "").replace(",", ".");
            b.append(" ").append(f.getKey()).append("=\"").append(s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")).append("\"");
        }
        return b.toString();
    }

    /** Multipart: "data" (the answers as JSON, the MCP tool's arguments) and, for C168, one or more "contract" files. */
    static Response create(Request r, String form) throws IOException {
        String json = r.field("data");
        if (json == null || json.isBlank()) return FormsWebService.error(400, "Lipsesc datele formularului (campul data)");
        Object parsed = JsonParser.parse(json);
        if (!(parsed instanceof JsonObject args)) return FormsWebService.error(400, "Datele formularului nu sunt un obiect JSON");
        McpServer.Built built;
        File zip = null;
        try {
            switch (form.toLowerCase(Locale.ROOT)) {
                case "c168" -> {
                    built = McpServer.c168(args);
                    zip = contractZip(r);
                    if (zip == null) return FormsWebService.error(400, "Atasati contractul de inchiriere (PDF sau imagine scanata)");
                }
                case "d212" -> built = McpServer.d212Rent(args);
                default -> {
                    return FormsWebService.error(404, "Formular web necunoscut: " + form);
                }
            }
            FormsWebService.Prepared p = FormsWebService.prepare(form.toUpperCase(Locale.ROOT), null, built.xml(), true, zip, null);
            if (p.error != null) return p.error;
            try {
                Result res = p.chosen.result;
                if (!res.hasPdf()) {
                    JsonObject o = new JsonObject();
                    o.put("resultCode", res.resultCode);
                    o.put("message", res.message);
                    o.put("xml", built.xml());
                    return FormsWebService.json(422, o);
                }
                Response.Builder b = Response.ok(res.pdf(), "application/pdf")
                        .header("Content-Disposition", "attachment; filename=\"" + built.fileName() + "\"")
                        .header("X-Result-Code", res.resultCode);
                // what to check and how the sums were worked out, for the page to show (ASCII, URL-encoded)
                String notes = String.join("\n", built.warnings()) + built.notes();
                if (!notes.isBlank()) b.header("X-Notes", java.net.URLEncoder.encode(notes.trim(), StandardCharsets.UTF_8));
                return b.build();
            } finally {
                p.chosen.result.cleanup();
            }
        } catch (IllegalArgumentException e) {
            return FormsWebService.error(400, e.getMessage());
        } finally {
            FormsWebService.deleteTemp(zip);
        }
    }

    /** The uploaded contract: a ZIP as is, else the file(s) put into contract.zip. Null when nothing was sent. */
    private static File contractZip(Request r) throws IOException {
        List<Multipart.Part> files = r.files("contract");
        if (files.isEmpty()) return null;
        if (files.size() == 1 && files.get(0).fileName() != null && files.get(0).fileName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return FormsWebService.saveTemp(new Request.Upload(files.get(0).bytes(), files.get(0).fileName()), ".zip");
        }
        Path dir = Files.createTempDirectory(Result.workDir(), "anaf");
        File zip = dir.resolve("contract.zip").toFile();
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            int i = 1;
            for (Multipart.Part f : files) {
                String name = f.fileName() == null || f.fileName().isBlank() ? "contract-" + i : new File(f.fileName().replace('\\', '/')).getName();
                z.putNextEntry(new ZipEntry(name.replaceAll("[^A-Za-z0-9._ -]", "_")));
                z.write(f.bytes());
                z.closeEntry();
                i++;
            }
        }
        return zip;
    }
}
