/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

/**
 * SPV (ANAF's private mailbox) through the card's certificate, for a program on this machine such as BusinessPilot.
 * Contract /spv/v1 (BP-276 section 10.1):
 *   GET  /version                       {spv:1, filing:1}                                  no key
 *   GET  /status                        addresses, versions, whether a session is open     no key
 *   GET  /spv/v1/session                state, subject, thumbprint, openedAt or closedReason
 *   POST /spv/v1/session/request        {reason, certificate?} -> 202; 409 if one is already waiting
 *   GET  /spv/v1/messages?days=1..60    ANAF's list as given, without cnp and serial; 423 without a session
 *   GET  /spv/v1/messages/{id}          the message as ANAF gives it (PDF or ZIP), X-Content-Sha256; 423 without a session
 * Every /spv call needs "Authorization: Bearer <key>": the key is created on first run in the user's DUKIntegrator
 * folder (spv-key, readable by the user only), or comes from ANAF_SPV_KEY / ANAF_SPV_KEY_FILE (a Docker secret).
 * Desktop: only calls from this machine, never from a browser page. Container: calls from the container network too,
 * never through a published port's public address. Nothing is stored and no message content is logged.
 */
final class SpvService {

    static final String BASE = System.getenv().getOrDefault("ANAF_SPV_URL", "https://webserviced.anaf.ro/SPVWS2/rest/");
    private static final Set<String> DROPPED = Set.of("cnp", "serial", "CNP", "Serial");
    private static volatile String key;

    // ------------------------------------------------------------------ public calls

    static Response version() {
        JsonObject o = new JsonObject();
        o.put("spv", 1);
        o.put("filing", 1);
        o.put("archive", 1);
        o.put("registers", 1);
        o.put("einvoice", 1);
        o.put("app", "easyforme.ro");
        o.put("version", System.getProperty("jpackage.app-version", ""));   // the stdio MCP relays only to its own version
        return FormsWebService.json(200, o);
    }

    static Response status(Request r) {
        JsonObject o = new JsonObject();
        String host = System.getenv("HOST");
        o.put("listening", (host == null || host.isBlank() ? "127.0.0.1" : host) + ":" + (System.getenv("PORT") == null ? Desktop.DEFAULT_PORT : System.getenv("PORT")));
        o.put("spv", 1);
        o.put("filing", 1);
        o.put("mode", SpvSession.headless() ? "container" : "desktop");
        o.put("sessionOpen", SpvSession.get().isOpen());
        return FormsWebService.json(200, o);
    }

    // ------------------------------------------------------------------ /spv/v1

    static Response session(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : FormsWebService.json(200, SpvSession.get().describe());
    }

    static Response requestSession(Request r) throws IOException {
        Response refused = guard(r);
        if (refused != null) return refused;
        JsonObject body = new JsonObject();
        byte[] bytes = r.bodyStream().readAllBytes();
        if (bytes.length > 0) {
            Object parsed = JsonParser.parse(new String(bytes, StandardCharsets.UTF_8));
            if (parsed instanceof JsonObject j) body = j;
        }
        String reason = body.optString("reason");
        if (reason.length() > 200) reason = reason.substring(0, 200);
        if (!SpvSession.get().request(reason, body.optString("certificate"))) {
            return error(409, "pending", "O cerere de sesiune asteapta deja raspunsul persoanei");
        }
        JsonObject o = SpvSession.get().describe();
        return FormsWebService.json(202, o);
    }

    static Response messages(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : listMessages(r);
    }

    private static Response listMessages(Request r) {
        int days;
        try {
            days = Integer.parseInt(r.q("days") == null ? "60" : r.q("days"));
        } catch (NumberFormatException e) {
            return error(400, "days", "days trebuie sa fie un numar intre 1 si 60");
        }
        if (days < 1 || days > 60) return error(400, "days", "days trebuie sa fie intre 1 si 60");
        var client = SpvSession.get().client();
        if (client == null) return error(423, "no_session", "Nu este deschisa nicio sesiune SPV (POST /spv/v1/session/request)");
        try {
            HttpResponse<byte[]> res = client.send(get(BASE + "listaMesaje?zile=" + days), HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) return anaf(res);
            Object parsed = JsonParser.parse(new String(res.body(), StandardCharsets.UTF_8));
            return FormsWebService.json(200, parsed instanceof JsonObject j ? strip(j) : wrap(parsed));
        } catch (java.net.http.HttpTimeoutException e) {
            return error(504, "anaf_timeout", "ANAF nu a raspuns la timp");
        } catch (Exception e) {
            return error(502, "anaf", "Apelul catre ANAF nu a reusit: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    static Response message(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : download(r);
    }

    private static Response download(Request r) {
        String id = r.p("id");
        if (id == null || !id.matches("\\d{1,20}")) return error(400, "id", "Identificatorul mesajului este numeric");
        var client = SpvSession.get().client();
        if (client == null) return error(423, "no_session", "Nu este deschisa nicio sesiune SPV (POST /spv/v1/session/request)");
        try {
            HttpResponse<byte[]> res = client.send(get(BASE + "descarcare?id=" + id), HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) return anaf(res);
            String type = res.headers().firstValue("Content-Type").orElse("application/octet-stream");
            if (type.toLowerCase(Locale.ROOT).startsWith("application/json") || type.toLowerCase(Locale.ROOT).startsWith("text/")) {
                // ANAF answers errors (wrong id, not yours) as JSON or text with 200
                return error(502, "anaf", new String(res.body(), StandardCharsets.UTF_8).trim());
            }
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(res.body()));
            return Response.ok(res.body(), type).header("X-Content-Sha256", sha)
                    .header("Content-Disposition", "attachment; filename=\"" + id + (type.contains("zip") ? ".zip" : ".pdf") + "\"").build();
        } catch (java.net.http.HttpTimeoutException e) {
            return error(504, "anaf_timeout", "ANAF nu a raspuns la timp");
        } catch (Exception e) {
            return error(502, "anaf", "Apelul catre ANAF nu a reusit: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ the app's own SPV page (desktop)

    private static final String PAGE = Portal.wrap(WebForms.resourceText("/spv.html"), "/spv");

    static Response page(Request r) {
        Response refused = pageGuard(r, false);
        return refused != null ? refused : Response.ok(PAGE, "text/html;charset=utf-8").build();
    }

    /** The session as the page shows it; each call also tells the session the page is still open. */
    static Response pageState(Request r) {
        Response refused = pageGuard(r, false);
        if (refused != null) return refused;
        SpvSession s = SpvSession.get();
        s.pageSeen();
        JsonObject o = s.describe();
        String why = s.pendingReason();
        if (why != null) o.put("requestedBy", why.isBlank() ? "un program de pe acest calculator" : why);
        o.put("pinFile", FolderWatcher.envPin() != null);
        o.put("sync", SpvSync.status());
        o.put("webhooks", SpvSync.webhooks().size());
        return FormsWebService.json(200, o);
    }

    static Response pageOpen(Request r) {
        Response refused = pageGuard(r, true);
        if (refused != null) return refused;
        SpvSession.get().accept();
        return FormsWebService.json(200, SpvSession.get().describe());
    }

    static Response pageDecline(Request r) {
        Response refused = pageGuard(r, true);
        if (refused != null) return refused;
        SpvSession.get().decline();
        return FormsWebService.json(200, SpvSession.get().describe());
    }

    static Response pageClose(Request r) {
        Response refused = pageGuard(r, true);
        if (refused != null) return refused;
        SpvSession.get().close("closed_by_person");
        return FormsWebService.json(200, SpvSession.get().describe());
    }

    static Response pageMessages(Request r) {
        Response refused = pageGuard(r, false);
        return refused != null ? refused : listMessages(r);
    }

    static Response pageMessage(Request r) {
        Response refused = pageGuard(r, false);
        if (refused != null) return refused;
        Response res = download(r);
        // shown in the browser, not saved, unless the page asks for a download
        if (!"1".equals(r.q("download"))) {
            res.headers.removeIf(h -> h[0].equalsIgnoreCase("Content-Disposition"));
            res.headers.add(new String[]{"Content-Disposition", "inline"});
        }
        return res;
    }

    /** Starts a synchronization: the session opens (PIN file, or the app's PIN dialog), what is missing is archived. */
    static Response pageSync(Request r) {
        Response refused = pageGuard(r, true);
        if (refused != null) return refused;
        SpvSession.get().pageSeen();
        boolean started = SpvSync.start("page", true);
        JsonObject o = SpvSync.status();
        o.put("started", started);
        return FormsWebService.json(started ? 202 : 200, o);
    }

    /** The archive, newest first: ?source=spv|efactura&tip=&cif=&q=&page=0&size=20. */
    static Response pageArchive(Request r) {
        Response refused = pageGuard(r, false);
        return refused != null ? refused : archiveList(r);
    }

    private static volatile boolean backfilled;

    private static Response archiveList(Request r) {
        try {
            if (!backfilled) backfilled = Invoices.backfill() >= 0;
            int size = Math.max(1, Math.min(100, number(r.q("size"), 20))), page = Math.max(0, number(r.q("page"), 0));
            Archive.Store store = Archive.store();
            Archive.Page result = store.list(r.q("source"), r.q("tip"), r.q("cif"), r.q("q"), r.q("since"), page * size, size);
            JsonObject o = new JsonObject();
            o.put("total", result.total());
            o.put("page", page);
            o.put("size", size);
            JsonArray items = new JsonArray();
            for (Archive.Message m : result.items()) {
                JsonObject item = m.json();
                Invoices.Invoice inv = m.source().equals("efactura") ? store.invoice(m.id()) : null;
                if (inv != null) item.put("invoice", inv.json(false));
                items.add(item);
            }
            o.put("items", items);
            o.put("tips", new JsonArray(store.distinct("tip")));
            o.put("cifs", new JsonArray(store.distinct("cif")));
            o.put("folder", Archive.dir().getAbsolutePath());
            o.put("now", java.time.Instant.now().toString());   // pass it back as "since" to ask only for what came after
            return FormsWebService.json(200, o);
        } catch (Throwable e) {
            String why = e.getMessage() == null ? "" : e.getMessage();
            if (why.contains("Conflicting lock") || why.contains("Could not set lock")) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("held in (\\S+)").matcher(why);
                return error(423, "archive_locked", "Baza de date a arhivei este deschisa in alt program" + (m.find() ? " (" + m.group(1).replaceAll(".*/", "") + ")" : "")
                        + ". Inchideti conexiunea de acolo (sau deschideti-o doar pentru citire) si reincarcati pagina.");
            }
            return error(500, "archive", "Arhiva nu poate fi citita: " + e.getClass().getSimpleName() + (why.isEmpty() ? "" : ": " + why));
        }
    }

    /** An archived document, shown in the browser (?download=1 saves it). */
    static Response pageArchived(Request r) {
        Response refused = pageGuard(r, false);
        return refused != null ? refused : archived(r);
    }

    /** The archived e-invoice as the PDF kept beside its ZIP (made now if missing). */
    static Response pageInvoice(Request r) {
        Response refused = pageGuard(r, false);
        return refused != null ? refused : invoicePdf(r);
    }

    static Response apiInvoicePdf(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : invoicePdf(r);
    }

    private static Response invoicePdf(Request r) {
        try {
            Archive.Store store = Archive.store();
            Archive.Message m = store.get("efactura", r.p("id"));
            Invoices.Invoice inv = store.invoice(r.p("id"));
            File f = Invoices.ensurePdf(m, inv);
            if (f == null) return error(404, "missing", "Factura nu este in arhiva");
            return Response.ok(f, "application/pdf").header("Content-Disposition", ("1".equals(r.q("download")) ? "attachment" : "inline")
                    + "; filename=\"factura-" + inv.number().replaceAll("[^0-9A-Za-z_-]", "_") + ".pdf\"").build();
        } catch (Throwable e) {
            return error(500, "archive", "Factura nu poate fi citita: " + e.getClass().getSimpleName());
        }
    }

    /** The e-mail's text (pasted on the page): the receipts it names are looked up on ANAF's public page and archived. */
    static Response pageReceipts(Request r) throws IOException {
        Response refused = pageGuard(r, true);
        return refused != null ? refused : receipts(r);
    }

    static Response apiReceipts(Request r) throws IOException {
        Response refused = guard(r);
        return refused != null ? refused : receipts(r);
    }

    private static Response receipts(Request r) throws IOException {
        byte[] body = r.bodyStream().readNBytes(2_000_000);
        String text = new String(body, StandardCharsets.UTF_8);
        java.util.List<Receipts.Line> lines = null;
        if (text.stripLeading().startsWith("{")) {
            try {
                if (JsonParser.parse(text) instanceof JsonObject j) {
                    if (j.get("pairs") != null) lines = Receipts.pairs(j);
                    else text = j.optString("text");
                }
            } catch (Exception ignored) {
                // not JSON after all: the text as it came
            }
        }
        try {
            return FormsWebService.json(200, lines != null ? Receipts.sync(lines) : Receipts.sync(text));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(503, "interrupted", "Sincronizarea recipiselor a fost intrerupta");
        } catch (Throwable e) {
            return error(500, "receipts", "Recipisele nu au putut fi aduse: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    /** ?cif=a,b (or all): a ZIP with those companies' folders and a database holding only their records. */
    static Response pageExport(Request r) {
        Response refused = pageGuard(r, false);
        return refused != null ? refused : export(r);
    }

    static Response apiExport(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : export(r);
    }

    private static Response export(Request r) {
        try {
            java.util.Set<String> cifs = new java.util.TreeSet<>();
            String asked = r.q("cif");
            if (asked == null || asked.isBlank() || asked.equals("all")) cifs.addAll(Archive.store().distinct("cif"));
            else for (String c : asked.split("[,;\\s]+")) if (!c.isBlank()) cifs.add(c.trim());
            if (cifs.isEmpty()) return error(400, "cif", "Alegeti cel putin o firma");
            File zip = Archive.export(cifs);
            return Response.ok(zip, "application/zip").header("Content-Disposition", "attachment; filename=\"" + zip.getName() + "\"").build();
        } catch (Throwable e) {
            return error(500, "export", "Exportul nu a reusit: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ /archive/v1, for other programs (the SPV key)

    static Response apiArchive(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : archiveList(r);
    }

    static Response apiArchived(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : archived(r);
    }

    /** The e-invoice of an e-Factura message: its main facts and the XML. */
    static Response apiInvoice(Request r) {
        Response refused = guard(r);
        if (refused != null) return refused;
        try {
            Invoices.Invoice inv = Archive.store().invoice(r.p("id"));
            return inv == null ? error(404, "missing", "Factura nu este in arhiva") : FormsWebService.json(200, inv.json(true));
        } catch (Throwable e) {
            return error(500, "archive", "Arhiva nu poate fi citita: " + e.getClass().getSimpleName());
        }
    }

    /** Starts a synchronization for a program; it needs the PIN file (no dialog is shown for a program). */
    static Response apiSync(Request r) {
        Response refused = guard(r);
        if (refused != null) return refused;
        boolean started = SpvSync.start("api", false);
        JsonObject o = SpvSync.status();
        o.put("started", started);
        return FormsWebService.json(started ? 202 : 200, o);
    }

    static Response apiSyncState(Request r) {
        Response refused = guard(r);
        return refused != null ? refused : FormsWebService.json(200, SpvSync.status());
    }

    private static Response archived(Request r) {
        try {
            Archive.Message m = Archive.store().get(r.p("source"), r.p("id"));
            File f = m == null ? null : Archive.file(m);
            if (f == null) return error(404, "missing", "Documentul nu este in arhiva");
            String name = m.source() + "-" + m.id() + f.getName().substring(f.getName().lastIndexOf('.'));
            return Response.ok(f, m.contentType()).header("Content-Disposition", ("1".equals(r.q("download")) ? "attachment" : "inline") + "; filename=\"" + name + "\"").build();
        } catch (Throwable e) {
            return error(500, "archive", "Arhiva nu poate fi citita: " + e.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ form sessions (FormSessions), on the page

    /** The forms the assistant works on, the one changed last first, each with where its sending is. */
    static Response pageForms(Request r) {
        Response refused = pageGuard(r, false);
        if (refused != null) return refused;
        try {
            JsonArray items = new JsonArray();
            for (FormSessions.Session s : FormSessions.list()) {
                JsonObject o = s.json();
                o.remove("report");
                o.put("hasReport", !s.data().optString("report").isBlank());
                o.put("sending", Submission.state(s.id()));
                items.add(o);
            }
            JsonObject o = new JsonObject();
            o.put("items", items);
            o.put("loginFile", Submission.loginFile().isFile());
            return FormsWebService.json(200, o);
        } catch (Throwable e) {
            return archiveError(e);
        }
    }

    /** One of a session's files, shown in the browser: /spv/page/forms/{id}/file/{pdf|signed|xml|proof}. */
    static Response pageFormFile(Request r) {
        Response refused = pageGuard(r, false);
        if (refused != null) return refused;
        try {
            FormSessions.Session s = FormSessions.find(r.p("id"));
            String kind = r.p("kind");
            File f = s == null || !java.util.List.of("pdf", "signed", "xml", "proof").contains(kind) || FormSessions.file(s, kind) == null ? null : FormSessions.file(s, kind).toFile();
            if (f == null) return error(404, "missing", "Fisierul nu exista");
            // ANAF's answer is shown as text: a page of another site is never run inside this one
            String type = kind.equals("xml") || kind.equals("proof") ? "text/plain;charset=utf-8" : "application/pdf";
            return Response.ok(f, type).header("Content-Disposition", ("1".equals(r.q("download")) ? "attachment" : "inline") + "; filename=\"" + f.getName() + "\"").build();
        } catch (Throwable e) {
            return archiveError(e);
        }
    }

    /** POST /spv/page/forms/{id}/{action}: sign, folder, send, code, confirm, cancel. */
    static Response pageFormAction(Request r) {
        Response refused = pageGuard(r, true);
        if (refused != null) return refused;
        try {
            String id = r.p("id");
            JsonObject o = switch (r.p("action")) {
                case "sign" -> FormSessions.sign(id, r.q("certificate"));
                case "folder" -> {
                    java.awt.Desktop.getDesktop().open(FormSessions.folder(FormSessions.need(id)).toFile());
                    yield new JsonObject();
                }
                case "send" -> Submission.start(id, r.q("method"));
                case "code" -> Submission.code(id, new String(r.body(), StandardCharsets.UTF_8));
                case "confirm" -> Submission.confirm(id);
                case "cancel" -> Submission.cancel(id);
                default -> throw new IllegalArgumentException("Actiune necunoscuta");
            };
            return FormsWebService.json(o.get("error") != null ? 422 : 200, o.get("error") != null ? withMessage(o) : o);
        } catch (IllegalArgumentException e) {
            return error(400, "bad_request", e.getMessage());
        } catch (Throwable e) {
            return archiveError(e);
        }
    }

    private static JsonObject withMessage(JsonObject o) {
        o.put("message", o.optString("error"));
        return o;
    }

    private static Response archiveError(Throwable e) {
        if (e instanceof java.sql.SQLException) return error(423, "archive_locked", "Baza de date a arhivei este deschisa in alt program. Inchideti-l si incercati din nou.");
        return error(500, "forms", e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    private static int number(String s, int fallback) {
        try {
            return s == null || s.isBlank() ? fallback : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * The page and its calls: only from this machine, at 127.0.0.1 or localhost, and from the page itself (a page of
     * another site gets nothing: no Origin of its own, and the browser marks the call as cross-site).
     */
    static Response pageGuard(Request r, boolean changes) {
        if (SpvSession.headless()) return error(404, "no_page", "Pagina SPV exista doar in aplicatia easyforme.ro");
        if (!AccessFilter.isLoopback(r.remoteAddress())) return error(403, "not_local", "Pagina SPV se deschide doar pe acest calculator");
        String host = r.header("Host");
        if (host == null || !host.matches("(127\\.0\\.0\\.1|localhost)(:\\d+)?")) return error(403, "host", "Deschideti pagina la 127.0.0.1");
        String site = r.header("Sec-Fetch-Site");
        if (site != null && !site.equals("same-origin") && !site.equals("none")) return error(403, "cross_site", "Pagina SPV nu se foloseste din alt site");
        String origin = r.header("Origin");
        if (origin != null && !origin.equals("http://" + host)) return error(403, "cross_site", "Pagina SPV nu se foloseste din alt site");
        if (changes && origin == null && site == null) return error(403, "cross_site", "Cererea trebuie sa vina din pagina SPV");
        return null;
    }

    // ------------------------------------------------------------------ helpers

    private static HttpRequest get(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).GET().build();
    }

    private static Response anaf(HttpResponse<byte[]> res) {
        JsonObject o = new JsonObject();
        o.put("error", "anaf");
        o.put("status", res.statusCode());
        res.headers().firstValue("Location").ifPresent(l -> o.put("location", l.replaceAll("[?#].*", "")));
        String text = new String(res.body(), StandardCharsets.UTF_8).trim();
        o.put("message", text.length() > 500 ? text.substring(0, 500) : text);
        return FormsWebService.json(502, o);
    }

    /** ANAF's list without the holder's personal code and the certificate's serial, everywhere they appear. */
    private static JsonObject strip(JsonObject o) {
        JsonObject out = new JsonObject();
        for (var e : o.entrySet()) {
            if (DROPPED.contains(e.getKey())) continue;
            Object v = e.getValue();
            if (v instanceof JsonObject j) v = strip(j);
            else if (v instanceof JsonArray a) {
                JsonArray b = new JsonArray();
                for (Object x : a) b.add(x instanceof JsonObject j ? strip(j) : x);
                v = b;
            }
            out.put(e.getKey(), v);
        }
        return out;
    }

    private static JsonObject wrap(Object v) {
        JsonObject o = new JsonObject();
        o.put("value", v);
        return o;
    }

    static Response error(int status, String code, String message) {
        JsonObject o = new JsonObject();
        o.put("error", code);
        o.put("message", message);
        return FormsWebService.json(status, o);
    }

    /** The key and where the call comes from; null when the call may go on. */
    static Response guard(Request r) {
        if (r.header("Origin") != null) return error(403, "browser", "SPV nu se foloseste dintr-o pagina web");
        String remote = r.remoteAddress();
        boolean local = AccessFilter.isLoopback(remote);
        if (!local && !(SpvSession.headless() && privateAddress(remote))) {
            return error(403, "not_local", "SPV raspunde doar programelor de pe acest calculator");
        }
        String host = r.header("Host");
        if (!SpvSession.headless() && (host == null || !host.matches("(127\\.0\\.0\\.1|localhost|\\[::1\\])(:\\d+)?"))) {
            return error(403, "host", "SPV raspunde doar la adresa 127.0.0.1");
        }
        String auth = r.header("Authorization");
        String expected = key();
        if (expected == null) return error(503, "no_key", "Cheia SPV nu poate fi creata sau citita");
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)
                || !MessageDigest.isEqual(auth.substring(7).trim().getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8))) {
            return Response.status(401).type(MediaType.APPLICATION_JSON)
                    .entity("{\"error\":\"key\",\"message\":\"Lipseste sau este gresita cheia SPV (Authorization: Bearer ...)\"}")
                    .header("WWW-Authenticate", "Bearer realm=\"spv\"").build();
        }
        return null;
    }

    /**
     * Calls that spend ANAF's request budget but need no key (the public registers): only from this machine, or in a
     * container from its own network, and never from a web page.
     */
    static Response localOnly(Request r) {
        if (r.header("Origin") != null) return error(403, "browser", "Registrele nu se folosesc dintr-o pagina web");
        String remote = r.remoteAddress();
        if (AccessFilter.isLoopback(remote) || SpvSession.headless() && privateAddress(remote)) return null;
        return error(403, "not_local", "Registrele raspund doar programelor de pe acest calculator");
    }

    private static boolean privateAddress(String address) {
        try {
            var a = java.net.InetAddress.getByName(address);
            return a.isSiteLocalAddress() || a.isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    /** ANAF_SPV_KEY, ANAF_SPV_KEY_FILE, else spv-key in the user's easyforme.ro folder, created on first use. */
    static synchronized String key() {
        if (key != null) return key;
        try {
            String env = System.getenv("ANAF_SPV_KEY");
            if (env != null && !env.isBlank()) return key = env.trim();
            String file = System.getenv("ANAF_SPV_KEY_FILE");
            if (file != null && !file.isBlank()) return key = Files.readString(new File(file).toPath()).trim();
            File f = keyFile();
            if (!f.isFile()) {
                byte[] b = new byte[32];
                new SecureRandom().nextBytes(b);
                f.getParentFile().mkdirs();
                Files.writeString(f.toPath(), HexFormat.of().formatHex(b));
                try {
                    Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // Windows: the user's profile folder is already private
                }
            }
            return key = Files.readString(f.toPath()).trim();
        } catch (IOException e) {
            return null;
        }
    }

    static File keyFile() {
        return new File(ro.incremental.anaf.common.AppDirs.dir(), "spv-key");
    }
}
