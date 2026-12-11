/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ANAF's public registers, for a program on this machine; no card and no account are needed, the answers are public.
 *   POST /registers/v1/vat         the VAT register, version 9                 {"codes": [123, ...], "date": "2026-12-08"}
 *   POST /registers/v1/efactura    the RO e-Factura register                   the same body
 *   POST /registers/v1/farmers     farmers under the special regime            the same body
 *   POST /registers/v1/religious   religious entities                          the same body
 *   GET  /registers/v1/statements?year=2025&cui=123   the annual statements (bilant) of one company
 * ANAF's limits are kept: 100 codes a request for the first two, 500 for the next two (longer lists are split), and
 * one request a second for the whole process, whoever asks. The answer is ANAF's own JSON, one per request made,
 * with the day asked about and when it was fetched; when ANAF cannot be reached the answer says "unavailable"
 * instead of an empty result.
 */
final class Registers {

    private record Register(String url, int most) {
    }

    private static final Map<String, Register> POSTS = Map.of(
            "vat", new Register("https://webservicesp.anaf.ro/api/PlatitorTvaRest/v9/tva", 100),
            "efactura", new Register("https://webservicesp.anaf.ro/api/registruroefactura/v1/interogare", 100),
            "farmers", new Register("https://webservicesp.anaf.ro/RegAgric/api/v2/ws/agric", 500),
            "religious", new Register("https://webservicesp.anaf.ro/RegCult/api/v2/ws/cult", 500));
    private static final String STATEMENTS = "https://webservicesp.anaf.ro/bilant";

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private static final Object PACE = new Object();
    private static long last;

    private Registers() {
    }

    static Response lookup(Request r) throws IOException {
        Response refused = SpvService.localOnly(r);
        if (refused != null) return refused;
        Register reg = POSTS.get(r.p("register"));
        if (reg == null) return SpvService.error(404, "register", "Registre: vat, efactura, farmers, religious, statements");
        Object parsed;
        try {
            parsed = JsonParser.parse(new String(r.bodyStream().readNBytes(2_000_000), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return SpvService.error(400, "body", "Corpul cererii este JSON: {\"codes\": [...], \"date\": \"aaaa-ll-zz\"}");
        }
        String date = LocalDate.now().toString();
        Set<String> codes = new LinkedHashSet<>();
        Object list = parsed;
        if (parsed instanceof JsonObject o) {
            if (!o.optString("date").isBlank() && !o.optString("date").equals("null")) date = o.optString("date").trim();
            list = o.get("codes");
        }
        if (list instanceof JsonArray a) {
            for (Object x : a) {
                // a plain code, or ANAF's own {"cui": 123, "data": "..."}
                String code = x instanceof JsonObject j ? j.optString("cui") : String.valueOf(x);
                if (x instanceof JsonObject j && !j.optString("data").isBlank() && !j.optString("data").equals("null")) date = j.optString("data").trim();
                code = code.trim().replaceFirst("(?i)^RO", "").replaceFirst("\\.0+$", "");
                if (code.matches("\\d{2,13}")) codes.add(code);
                else return SpvService.error(400, "code", "Cod fiscal nevalid: " + code);
            }
        }
        if (codes.isEmpty()) return SpvService.error(400, "codes", "Lipsesc codurile fiscale (\"codes\")");
        if (!date.matches("\\d{4}-\\d{2}-\\d{2}")) return SpvService.error(400, "date", "Data este aaaa-ll-zz");
        if (codes.size() > 5000) return SpvService.error(400, "codes", "Cel mult 5000 de coduri intr-o cerere");

        JsonArray responses = new JsonArray();
        List<String> all = new ArrayList<>(codes);
        for (int i = 0; i < all.size(); i += reg.most()) {
            StringBuilder body = new StringBuilder("[");
            for (String c : all.subList(i, Math.min(all.size(), i + reg.most()))) {
                body.append(body.length() > 1 ? "," : "").append("{\"cui\":").append(c).append(",\"data\":\"").append(date).append("\"}");
            }
            body.append("]");
            HttpRequest req = HttpRequest.newBuilder(URI.create(reg.url())).timeout(Duration.ofSeconds(45)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
            Object answer;
            try {
                answer = send(req);
            } catch (Unavailable e) {
                return unavailable(e.getMessage());
            }
            responses.add(answer);
        }
        JsonObject out = new JsonObject();
        out.put("register", r.p("register"));
        out.put("source", reg.url());
        out.put("date", date);
        out.put("fetchedAt", Instant.now().toString());
        out.put("codes", all.size());
        out.put("responses", responses);
        return FormsWebService.json(200, out);
    }

    static Response statements(Request r) {
        Response refused = SpvService.localOnly(r);
        if (refused != null) return refused;
        String year = r.q("year"), cui = r.q("cui");
        if (year == null || !year.matches("\\d{4}") || cui == null || !cui.replaceFirst("(?i)^RO", "").matches("\\d{2,13}")) {
            return SpvService.error(400, "query", "?year=aaaa&cui=cod fiscal");
        }
        Object answer;
        try {
            answer = send(HttpRequest.newBuilder(URI.create(STATEMENTS + "?an=" + year + "&cui=" + cui.replaceFirst("(?i)^RO", ""))).timeout(Duration.ofSeconds(45)).GET().build());
        } catch (Unavailable e) {
            return unavailable(e.getMessage());
        }
        JsonObject out = new JsonObject();
        out.put("register", "statements");
        out.put("source", STATEMENTS);
        out.put("year", year);
        out.put("fetchedAt", Instant.now().toString());
        out.put("response", answer);
        return FormsWebService.json(200, out);
    }

    private static final class Unavailable extends Exception {
        Unavailable(String why) {
            super(why);
        }
    }

    /** One request to ANAF, never sooner than a second after the one before; ANAF's JSON, or {status, text} when it is not JSON. */
    private static Object send(HttpRequest req) throws Unavailable {
        HttpResponse<String> res;
        synchronized (PACE) {
            long wait = last + 1050 - System.currentTimeMillis();
            try {
                if (wait > 0) Thread.sleep(wait);
                res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Unavailable("intrerupt");
            } catch (IOException e) {
                throw new Unavailable(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            } finally {
                last = System.currentTimeMillis();
            }
        }
        String body = res.body() == null ? "" : res.body().trim();
        if (res.statusCode() >= 500 || res.statusCode() == 429) throw new Unavailable("ANAF a raspuns " + res.statusCode());
        try {
            Object parsed = JsonParser.parse(body);
            if (res.statusCode() == 200) return parsed;
            JsonObject o = new JsonObject();
            o.put("status", res.statusCode());
            o.put("body", parsed);
            return o;
        } catch (Exception notJson) {
            // ANAF answers with an HTML page when it is overloaded or in maintenance
            if (res.statusCode() == 200 || body.startsWith("<")) throw new Unavailable("ANAF nu a raspuns cu date (" + res.statusCode() + ")");
            JsonObject o = new JsonObject();
            o.put("status", res.statusCode());
            o.put("text", body.length() > 500 ? body.substring(0, 500) : body);
            return o;
        }
    }

    private static Response unavailable(String why) {
        JsonObject o = new JsonObject();
        o.put("error", "unavailable");
        o.put("message", "ANAF nu poate fi interogat acum: " + why);
        o.put("at", Instant.now().toString());
        return FormsWebService.json(503, o);
    }
}
