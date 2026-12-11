/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Issued e-invoices sent to RO e-Factura for another program (BusinessPilot), which names each one by its own
 * document id:
 *   POST /einvoice/v1/submissions {documentId, cif, standard, xml}
 *   GET  /einvoice/v1/submissions/{documentId}
 *   GET  /einvoice/v1/authorisation
 *
 * A document id is uploaded once. The same id with the same XML gives back the first submission; with another XML it
 * is refused, unless the first never left this machine. Every submission says how it ended:
 *   sent      ANAF answered with an upload index
 *   not_sent  nothing reached ANAF (no authorisation, no connection, ANAF refused it): safe to submit again
 *   unknown   the request left and no answer came; it is never sent again from here. It becomes "sent" when the
 *             invoice turns up in the archive of ANAF's messages
 * and its status moves on by itself: pending, sent, ok, nok, unknown, not_sent.
 *
 * The call to ANAF uses the OAuth authorisation when there is one (AnafOauth, https://api.anaf.ro), else the card
 * (https://webserviceapl.anaf.ro). The environment is ANAF's TEST one unless the person turned production on: the
 * file "einvoice-environment" in the user's easyforme.ro folder, holding the word prod.
 */
final class Einvoice {
    private static final Pattern DOCUMENT_ID = Pattern.compile("[A-Za-z0-9._:-]{1,80}");
    private static final Object LOCK = new Object();
    private static final long[] CHECK_AFTER_MINUTES = {1, 2, 5, 10, 30, 60};
    private static final int MAX_CHECKS = 60;   // ANAF allows 100 status questions a day for one message
    private static final long GAP_MS = 150;     // ANAF allows 1000 calls a minute in all
    private static long lastCall;
    private static volatile boolean scheduled;

    private Einvoice() {
    }

    /** No authorisation and no card: nothing was sent. */
    static final class NoAuthorisation extends Exception {
        NoAuthorisation(String message) {
            super(message);
        }
    }

    record Answer(int status, String body) {
    }

    static String environment() {
        File f = new File(ro.incremental.anaf.common.AppDirs.dir(), "einvoice-environment");
        try {
            return f.isFile() && Files.readString(f.toPath()).trim().equalsIgnoreCase("prod") ? "prod" : "test";
        } catch (IOException e) {
            return "test";
        }
    }

    private static String now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
    }

    // ------------------------------------------------------------------ the routes

    static Response submit(Request r) {
        Response refused = SpvService.guard(r);
        if (refused != null) return refused;
        try {
            Object body = JsonParser.parse(new String(r.body(), StandardCharsets.UTF_8));
            if (!(body instanceof JsonObject in)) return SpvService.error(400, "bad_request", "Corpul cererii este un obiect JSON");
            String id = in.optString("documentId").trim(), cif = in.optString("cif").trim().replaceAll("(?i)^RO", ""), xml = in.optString("xml");
            String standard = in.optString("standard").isBlank() ? "UBL" : in.optString("standard").trim().toUpperCase(Locale.ROOT);
            if (!DOCUMENT_ID.matcher(id).matches()) return SpvService.error(400, "bad_request", "documentId: 1-80 caractere din litere, cifre . _ : -");
            if (!cif.matches("\\d{2,13}")) return SpvService.error(400, "bad_request", "cif este numeric");
            if (!List.of("UBL", "CN", "CII", "RASP").contains(standard)) return SpvService.error(400, "bad_request", "standard: UBL, CN, CII sau RASP");
            if (xml.isBlank()) return SpvService.error(400, "bad_request", "Lipseste xml");
            start();
            synchronized (LOCK) {
                String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(xml.getBytes(StandardCharsets.UTF_8)));
                Archive.Store store = Archive.store();
                JsonObject old = store.submission(id);
                if (old != null && !old.optString("status").equals("not_sent")) {
                    if (!old.optString("sha256").equals(sha)) {
                        JsonObject o = new JsonObject();
                        o.put("error", "conflict");
                        o.put("message", "documentId " + id + " a fost deja trimis cu alt continut");
                        o.put("submission", old);
                        return FormsWebService.json(409, o);
                    }
                    old.put("duplicate", true);
                    return FormsWebService.json(200, old);
                }
                JsonObject s = new JsonObject();
                s.put("documentId", id);
                s.put("cif", cif);
                s.put("standard", standard);
                s.put("sha256", sha);
                s.put("environment", environment());
                s.put("createdAt", old != null ? old.optString("createdAt") : now());
                try {
                    Invoices.Invoice parsed = Invoices.parse("nou", xml.getBytes(StandardCharsets.UTF_8));
                    s.put("number", parsed.number());
                    s.put("supplierCif", parsed.supplierCif());
                } catch (Exception notUbl) {
                    // found again in ANAF's messages only when its number can be read
                }
                // written before the upload: a submission cut short is "unknown" afterwards, never sent twice
                s.put("status", "pending");
                store.saveSubmission(s);
                upload(s, xml);
                store.saveSubmission(s);
                return FormsWebService.json(200, s);
            }
        } catch (IOException e) {
            return SpvService.error(400, "bad_request", "JSON nevalid: " + e.getMessage());
        } catch (Exception e) {
            return failure(e);
        }
    }

    static Response status(Request r) {
        Response refused = SpvService.guard(r);
        if (refused != null) return refused;
        try {
            start();
            synchronized (LOCK) {
                JsonObject s = Archive.store().submission(r.p("documentId"));
                if (s == null) return SpvService.error(404, "missing", "Nu exista o trimitere cu acest documentId");
                if ("1".equals(r.q("refresh"))) {
                    if (s.optString("status").equals("sent")) check(s);
                    else if (s.optString("status").equals("unknown")) settle(s);
                }
                return FormsWebService.json(200, s);
            }
        } catch (Exception e) {
            return failure(e);
        }
    }

    static Response authorisation(Request r) {
        Response refused = SpvService.guard(r);
        if (refused != null) return refused;
        JsonObject o = AnafOauth.describe();
        o.remove("configFile");
        o.put("environment", environment());
        o.put("card", SpvSession.get().isOpen());
        return FormsWebService.json(200, o);
    }

    // ------------------------------------------------------------------ the authorisation, on the SPV page

    /** GET /spv/page/einvoice: whether the OAuth authorisation is set up and until when it holds. */
    static Response pageState(Request r) {
        Response refused = SpvService.pageGuard(r, false);
        if (refused != null) return refused;
        JsonObject o = AnafOauth.describe();
        o.put("environment", environment());
        return FormsWebService.json(200, o);
    }

    /** POST /spv/page/einvoice/{action}: "authorise" gives the address to open; "code" takes what ANAF sent the browser back with. */
    static Response pageAction(Request r) {
        Response refused = SpvService.pageGuard(r, true);
        if (refused != null) return refused;
        try {
            JsonObject o = new JsonObject();
            if (r.p("action").equals("authorise")) {
                String url = AnafOauth.authorizeUrl();
                if (url == null) return SpvService.error(409, "not_configured", "Lipseste fisierul anaf-oauth cu client_id, client_secret si redirect_uri");
                o.put("url", url);
            } else if (r.p("action").equals("code")) {
                AnafOauth.exchange(new String(r.body(), StandardCharsets.UTF_8));
                o = AnafOauth.describe();
            } else return SpvService.error(400, "bad_request", "Actiune necunoscuta");
            return FormsWebService.json(200, o);
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            return SpvService.error(422, "oauth", e.getMessage());
        } catch (Exception e) {
            return failure(e);
        }
    }

    /** GET /einvoice/callback?code=...&state=...: where ANAF sends the browser back when redirect_uri is this app. */
    static Response callback(Request r) {
        if (!AccessFilter.isLoopback(r.remoteAddress())) return SpvService.error(403, "not_local", "Doar de pe acest calculator");
        String text;
        try {
            if (r.q("code") == null || r.q("state") == null) throw new IllegalArgumentException("Lipseste codul de autorizare");
            AnafOauth.exchange("?code=" + java.net.URLEncoder.encode(r.q("code"), StandardCharsets.UTF_8) + "&state=" + java.net.URLEncoder.encode(r.q("state"), StandardCharsets.UTF_8));
            text = "Autorizarea e-Factura a fost salvata. Puteti inchide aceasta pagina.";
        } catch (Exception e) {
            text = "Autorizarea nu a reusit: " + e.getMessage();
        }
        return Response.ok("<!DOCTYPE html><meta charset=\"utf-8\"><title>easyforme.ro</title><p style=\"font-family:sans-serif;margin:3rem\">"
                + text.replace("&", "&amp;").replace("<", "&lt;") + "</p>", "text/html;charset=utf-8").build();
    }

    private static Response failure(Exception e) {
        if (e instanceof java.sql.SQLException) return SpvService.error(423, "archive_locked", "Baza de date a arhivei este deschisa in alt program");
        return SpvService.error(500, "einvoice", e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    // ------------------------------------------------------------------ upload, status, settling

    /** Uploads once and writes into the submission how it ended. */
    private static void upload(JsonObject s, String xml) {
        Answer a;
        try {
            a = call(s.optString("environment"), "upload?standard=" + s.optString("standard") + "&cif=" + s.optString("cif"), xml);
        } catch (NoAuthorisation e) {
            end(s, "not_sent", "no_authorisation", e.getMessage());
            return;
        } catch (java.net.ConnectException | java.net.http.HttpConnectTimeoutException | java.nio.channels.UnresolvedAddressException | javax.net.ssl.SSLHandshakeException e) {
            end(s, "not_sent", "no_connection", String.valueOf(e.getMessage()));   // the connection was never made
            return;
        } catch (Exception e) {
            end(s, "unknown", "no_answer", e.getClass().getSimpleName() + ": " + e.getMessage());
            return;
        }
        String index = attr(a.body(), "index_incarcare");
        if (a.status() == 200 && index != null && "0".equals(attr(a.body(), "ExecutionStatus"))) {
            s.put("outcome", "sent");
            s.put("status", "sent");
            s.put("uploadIndex", index);
            s.put("sentAt", now());
            s.put("checks", 0);
            s.remove("reason");
            s.remove("message");
        } else if (a.status() == 401 || a.status() == 403) {
            end(s, "not_sent", "no_authorisation", "ANAF a raspuns " + a.status());
        } else if (a.status() == 429) {
            end(s, "not_sent", "rate_limited", "ANAF a raspuns 429");
        } else if (attr(a.body(), "errorMessage") != null || a.status() >= 400 && a.status() < 500) {
            String said = attr(a.body(), "errorMessage");
            end(s, "not_sent", "refused", said != null ? said : "ANAF a raspuns " + a.status());
        } else {
            end(s, "unknown", "no_answer", "ANAF a raspuns " + a.status());
        }
    }

    private static void end(JsonObject s, String outcome, String reason, String message) {
        s.put("outcome", outcome);
        s.put("status", outcome);
        s.put("reason", reason);
        s.put("message", message == null ? "" : message.length() > 500 ? message.substring(0, 500) : message);
        if (outcome.equals("unknown")) s.put("sentAt", now());
    }

    /** Asks ANAF what became of an upload: ok or nok with the id of the answer to download, else still being processed. */
    private static void check(JsonObject s) throws Exception {
        try {
            Answer a = call(s.optString("environment"), "stareMesaj?id_incarcare=" + s.optString("uploadIndex"), null);
            String stare = attr(a.body(), "stare");
            if (a.status() == 200 && stare != null && (stare.equalsIgnoreCase("ok") || stare.equalsIgnoreCase("nok"))) {
                s.put("status", stare.toLowerCase(Locale.ROOT));
                if (attr(a.body(), "id_descarcare") != null) s.put("downloadId", attr(a.body(), "id_descarcare"));
                s.put("settledAt", now());
            }
        } catch (NoAuthorisation e) {
            s.put("message", e.getMessage());
        } catch (IOException e) {
            // asked again later
        }
        s.put("checks", number(s, "checks") + 1);
        s.put("checkedAt", now());
        Archive.store().saveSubmission(s);
    }

    /** An "unknown" submission whose invoice is among ANAF's archived messages was sent after all. */
    private static void settle(JsonObject s) throws Exception {
        if (s.optString("number").isBlank()) return;
        Archive.Store store = Archive.store();
        Instant sent = Instant.parse(s.optString("sentAt")).minus(Duration.ofMinutes(10));
        for (String id : store.invoiceIds(s.optString("number"), s.optString("supplierCif"))) {
            Archive.Message m = store.get("efactura", id);
            if (m == null || m.downloadedAt() == null || Instant.parse(m.downloadedAt()).isBefore(sent)) continue;
            s.put("outcome", "sent");
            s.put("status", m.tip() != null && m.tip().toUpperCase(Locale.ROOT).contains("EROR") ? "nok" : "ok");
            if (m.idSolicitare() != null) s.put("uploadIndex", m.idSolicitare());
            s.put("downloadId", m.id());
            s.put("settledAt", now());
            s.put("reason", "found_in_messages");
            store.saveSubmission(s);
            return;
        }
        s.put("checkedAt", now());
        store.saveSubmission(s);
    }

    private static int number(JsonObject s, String key) {
        try {
            return Integer.parseInt(s.optString(key));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String attr(String xml, String name) {
        Matcher m = Pattern.compile("\\b" + name + "\\s*=\\s*\"([^\"]*)\"").matcher(xml == null ? "" : xml);
        return m.find() ? m.group(1) : null;
    }

    // ------------------------------------------------------------------ the call to ANAF

    /** One e-Factura call, paced; a body makes it a POST. */
    static Answer call(String environment, String path, String body) throws Exception {
        synchronized (Einvoice.class) {
            long wait = lastCall + GAP_MS - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            lastCall = System.currentTimeMillis();
        }
        String standIn = System.getenv("ANAF_EINVOICE_BASE");   // a stand-in for ANAF, to try the routes without it
        if (standIn != null && !standIn.isBlank()) {
            return send(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(), standIn + path, body, null);
        }
        String bearer = AnafOauth.bearer();
        if (bearer != null) {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
            String url = "https://api.anaf.ro/" + environment + "/FCTEL/rest/" + path;
            Answer a = send(http, url, body, bearer);
            // a refused token means ANAF took nothing: renewed and asked once more
            if (a.status() == 401 && AnafOauth.refresh() && (bearer = AnafOauth.bearer()) != null) a = send(http, url, body, bearer);
            return a;
        }
        SpvSession card = SpvSession.get();
        boolean opened = !card.isOpen();
        if (opened && !card.openForSync(false)) {
            throw new NoAuthorisation("Nu exista autorizare OAuth pentru e-Factura, iar sesiunea cu cardul nu s-a deschis (" + card.closedReason() + ")");
        }
        card.hold(true);
        try {
            HttpClient http = card.client();
            if (http == null) throw new NoAuthorisation("Sesiunea cu cardul s-a inchis");
            return send(http, "https://webserviceapl.anaf.ro/" + environment + "/FCTEL/rest/" + path, body, null);
        } finally {
            card.hold(false);
            if (opened) card.close("call_done");
        }
    }

    private static Answer send(HttpClient http, String url, String body, String bearer) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(90));
        if (bearer != null) b.header("Authorization", "Bearer " + bearer);
        if (body == null) b.GET();
        else b.header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(r.statusCode(), r.body() == null ? "" : r.body());
    }

    // ------------------------------------------------------------------ in the background

    /**
     * Started with the first call: what was cut short while being sent becomes "unknown"; then, every two minutes,
     * sent uploads are asked about (after 1, 2, 5, 10, 30 minutes, then hourly) and unknown ones looked for in the archive.
     */
    static void start() {
        if (scheduled) return;
        synchronized (LOCK) {
            if (scheduled) return;
            scheduled = true;
        }
        Thread.ofPlatform().name("einvoice").daemon().start(() -> {
            try {
                synchronized (LOCK) {
                    for (JsonObject s : Archive.store().submissions("pending")) {
                        end(s, "unknown", "interrupted", "Aplicatia s-a oprit in timpul trimiterii");
                        Archive.store().saveSubmission(s);
                    }
                }
            } catch (Exception e) {
                // tried again at the next start
            }
            while (true) {
                try {
                    Thread.sleep(120_000);
                    List<JsonObject> sent, unknown;
                    synchronized (LOCK) {
                        sent = Archive.store().submissions("sent");
                        unknown = Archive.store().submissions("unknown");
                    }
                    for (JsonObject s : sent) {
                        int checks = number(s, "checks");
                        if (checks >= MAX_CHECKS) continue;
                        String last = s.optString("checkedAt").isBlank() ? s.optString("sentAt") : s.optString("checkedAt");
                        long due = CHECK_AFTER_MINUTES[Math.min(checks, CHECK_AFTER_MINUTES.length - 1)];
                        if (Instant.parse(last).plus(Duration.ofMinutes(due)).isAfter(Instant.now())) continue;
                        synchronized (LOCK) {
                            JsonObject fresh = Archive.store().submission(s.optString("documentId"));
                            if (fresh != null && fresh.optString("status").equals("sent")) check(fresh);
                        }
                    }
                    for (JsonObject s : unknown) {
                        synchronized (LOCK) {
                            settle(s);
                        }
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Exception e) {
                    // the archive busy, or ANAF away: the next round tries again
                }
            }
        });
    }
}
