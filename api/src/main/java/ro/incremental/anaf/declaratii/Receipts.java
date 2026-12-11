/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Receipts (recipise) for filed declarations, from ANAF's public "StareD112" page. ANAF's e-mail "Documente noi SPV"
 * lists them as
 *   - CIF 123: recipisa pentru CIF 123, tip D406, numar_inregistrare INTERNT-1324713515-2026/02-12-2026, perioada raportare 10.2026
 * The index (1324713515) and the tax code open https://epatrim.anaf.ro/StareD112/vizualizareStare.do, which answers
 * with every document filed for that tax code in the last three months; each valid one has its receipt as a PDF
 * (/StareD112/ObtineRecipisa?numefisier=<index>.pdf, in the same session). One lookup per tax code is enough. The
 * receipts not yet in the archive (source "recipisa", id = the index) are downloaded and recorded. No card is needed.
 */
final class Receipts {

    static final String BASE = System.getenv().getOrDefault("ANAF_STARE_URL", "https://epatrim.anaf.ro/StareD112/");

    /** One "recipisa pentru CIF" line of the e-mail. */
    record Line(String cif, String form, String index, String registered, String period, boolean counter) {
    }

    private static final Pattern LINE = Pattern.compile(
            "recipisa pentru CIF\\s+(\\d+)\\s*,\\s*tip\\s+([\\w-]+)\\s*,\\s*numar_inregistrare\\s+INTERNT-(\\d+)-\\d{4}/([\\d.-]+)(?:\\s*,\\s*perioada raportare\\s+([\\d.]+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern CELL = Pattern.compile("<td[^>]*>(.*?)</td>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile("href=\"([^\"]*ObtineRecipisa[^\"]*)\"", Pattern.CASE_INSENSITIVE);

    private Receipts() {
    }

    static List<Line> parse(String text) {
        List<Line> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = LINE.matcher(text);
        while (m.find()) out.add(new Line(m.group(1), m.group(2).toUpperCase(java.util.Locale.ROOT), m.group(3), m.group(4), m.group(5), false));
        return out;
    }

    /**
     * Pairs already read by the caller (the page reads the text as the person types): {"pairs": [{"cif", "id",
     * "ghiseu": true for a document filed at the counter, "period"}]}.
     */
    static List<Line> pairs(JsonObject body) {
        List<Line> out = new ArrayList<>();
        if (body.get("pairs") instanceof JsonArray pairs) {
            for (Object x : pairs) {
                if (!(x instanceof JsonObject o)) continue;
                String cif = o.optString("cif").trim(), id = o.optString("id").trim();
                if (!cif.matches("\\d{2,13}") || !id.matches("[\\w./-]{1,40}")) continue;
                String period = o.optString("period").trim();
                out.add(new Line(cif, "", id, "", period.isEmpty() || period.equals("null") ? null : period, "true".equals(o.optString("ghiseu"))));
            }
        }
        return out;
    }

    /** Looks up each tax code in the text once and archives the receipts that are not archived yet. */
    static JsonObject sync(String text) throws Exception {
        return sync(parse(text));
    }

    /**
     * Filed over the internet: one lookup per tax code (ANAF answers with all its documents). Filed at the counter:
     * one lookup per pair, since what ANAF lists for a counter number is not known to cover the others.
     */
    static synchronized JsonObject sync(List<Line> lines) throws Exception {
        JsonObject result = new JsonObject();
        result.put("lines", lines.size());
        if (lines.isEmpty()) {
            result.put("message", "Nu am gasit nicio linie cu \"recipisa pentru CIF\"");
            return result;
        }
        Map<String, Line> firstByCif = new LinkedHashMap<>();
        Map<String, Line> byIndex = new LinkedHashMap<>();
        for (Line l : lines) {
            firstByCif.putIfAbsent(l.counter() ? "ghiseu " + l.cif() + " " + l.index() : l.cif(), l);
            byIndex.putIfAbsent(l.index(), l);
        }
        Archive.Store store = Archive.store();
        HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER))
                .connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build();
        int found = 0, added = 0, already = 0, noReceipt = 0, failed = 0;
        JsonArray problems = new JsonArray();
        JsonArray fresh = new JsonArray();
        for (Line first : firstByCif.values()) {
            String html;
            try {
                HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(BASE + "vizualizareStare.do")).timeout(Duration.ofSeconds(60))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString("ghiseu=" + (first.counter() ? "Y" : "N") + "&id="
                                + java.net.URLEncoder.encode(first.index(), StandardCharsets.UTF_8) + "&cui=" + first.cif())).build(), HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode() != 200) throw new java.io.IOException("ANAF " + res.statusCode());
                html = new String(res.body(), StandardCharsets.ISO_8859_1);
            } catch (Exception e) {
                failed++;
                problems.add("CIF " + first.cif() + ": " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage()));
                continue;
            }
            int rows = 0;
            // ANAF's table does not close every row: a row is what follows each <tr
            for (String rowHtml : html.split("(?i)<tr\\b")) {
                List<String> cells = new ArrayList<>();
                Matcher cell = CELL.matcher(rowHtml);
                while (cell.find()) cells.add(cell.group(1));
                if (cells.size() < 6 || !plain(cells.get(0)).matches("[\\w./-]*\\d[\\w./-]*")) continue;
                rows++;
                found++;
                String index = plain(cells.get(0)), form = plain(cells.get(1)), state = plain(cells.get(2)), registered = plain(cells.get(3)), loaded = plain(cells.get(5));
                Matcher link = LINK.matcher(cells.get(4));
                if (!link.find()) {
                    // ANAF lists the document but no longer offers its receipt: the facts are kept, without a PDF
                    noReceipt++;
                    Archive.Message known = store.get("recipisa", index);
                    // the state can still change (in prelucrare -> valid): the newest facts replace the older note
                    if (known != null && known.size() == 0 && !known.detalii().contains(state)) {
                        store.remove("recipisa", index);
                        known = null;
                    }
                    if (known == null) {
                        Line mail = byIndex.get(index);
                        String created = Archive.normalDate(loaded.replace("-", "") + "0000");
                        Archive.Message info = new Archive.Message("recipisa", index, first.cif(), form, "recipisa " + form + ", " + registered
                                + (mail != null && mail.period() != null ? ", perioada raportare " + mail.period() : "") + ": " + state + (first.counter() ? " (depus la ghiseu)" : "") + " (fara PDF pe pagina ANAF)",
                                loaded, created, index, "", "", "", 0, Instant.now().toString());
                        store.add(info);
                        fresh.add(info.json());
                    }
                    continue;
                }
                Archive.Message known = store.get("recipisa", index);
                if (known != null && known.size() > 0) {
                    already++;
                    continue;
                }
                if (known != null) store.remove("recipisa", index);   // noted earlier without its PDF
                try {
                    HttpResponse<byte[]> pdf = http.send(HttpRequest.newBuilder(URI.create(BASE).resolve(link.group(1).replace("&amp;", "&"))).timeout(Duration.ofSeconds(90)).GET().build(),
                            HttpResponse.BodyHandlers.ofByteArray());
                    byte[] body = pdf.body();
                    if (pdf.statusCode() != 200 || body.length < 5 || body[0] != '%') throw new java.io.IOException("nu am primit un PDF (" + pdf.statusCode() + ")");
                    Line mail = byIndex.get(index);
                    String created = Archive.normalDate(loaded.replace("-", "") + "0000");
                    String file = Archive.save("recipisa", first.cif(), created, index, body);
                    String details = "recipisa " + form + ", " + registered + (mail != null && mail.period() != null ? ", perioada raportare " + mail.period() : "") + ": " + state + (first.counter() ? " (depus la ghiseu)" : "");
                    Archive.Message msg = new Archive.Message("recipisa", index, first.cif(), form, details, loaded, created, index, file, "application/pdf",
                            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)), body.length, Instant.now().toString());
                    store.add(msg);
                    added++;
                    fresh.add(msg.json());
                    Thread.sleep(300);   // gently with ANAF
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw e;
                } catch (Exception e) {
                    failed++;
                    problems.add(index + " (" + form + "): " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
                }
            }
            if (rows == 0) {
                failed++;
                problems.add("CIF " + first.cif() + ": ANAF nu a dat nicio lista pentru " + (first.counter() ? "numarul de la ghiseu " : "indexul ") + first.index()
                        + " (mai vechi de trei luni, sau CIF gresit)");
            }
        }
        result.put("taxCodes", firstByCif.size());
        result.put("found", found);
        result.put("new", added);
        result.put("alreadyArchived", already);
        result.put("withoutReceipt", noReceipt);
        result.put("failed", failed);
        if (!problems.isEmpty()) result.put("problems", problems);
        result.put("added", fresh);
        return result;
    }

    private static String plain(String html) {
        return html.replaceAll("<[^>]+>", " ").replace("&nbsp;", " ").replaceAll("\\s+", " ").trim();
    }
}
