/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Brings what is new in SPV into the local archive (Archive): the SPV messages of the last 60 days and, for each tax
 * code the certificate acts for, the e-invoices ANAF lists. A message already in the archive (same source and ANAF
 * id) is not downloaded again. Runs when the person presses "Sincronizează", at start and every few hours
 * (ANAF_SPV_SYNC_HOURS, default 4 in the desktop app, 0 turns it off). A scheduled run needs the PIN file and never
 * shows a dialog; if the card refuses the PIN, scheduled runs stop until a synchronization started by the person
 * works, so the card is not locked. The session it opens it also closes.
 * New messages: a system notification, and a POST to each address in webhooks.txt (the user's easyforme.ro folder,
 * one URL per line); an address that fails is skipped.
 */
final class SpvSync {

    static final String EFACTURA = System.getenv().getOrDefault("ANAF_EFACTURA_URL", "https://webserviceapl.anaf.ro/prod/FCTEL/rest/");

    /** Set by the desktop app: shows a system notification. */
    static volatile Consumer<String> notifier;

    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static volatile String lastRun, lastError, lastTrigger, progress;
    private static volatile int lastNew = -1, lastFailed;

    private SpvSync() {
    }

    static JsonObject status() {
        JsonObject o = new JsonObject();
        o.put("running", RUNNING.get());
        if (progress != null) o.put("progress", progress);
        if (lastRun != null) o.put("lastRun", lastRun);
        if (lastTrigger != null) o.put("lastTrigger", lastTrigger);
        if (lastNew >= 0) o.put("lastNew", lastNew);
        if (lastFailed > 0) o.put("lastFailed", lastFailed);
        if (lastError != null) o.put("lastError", lastError);
        o.put("everyHours", hours());
        o.put("suspended", suspendedFile().isFile());
        return o;
    }

    static int hours() {
        try {
            String h = System.getenv("ANAF_SPV_SYNC_HOURS");
            return h == null || h.isBlank() ? (SpvSession.headless() ? 0 : 4) : Math.max(0, Integer.parseInt(h.trim()));
        } catch (NumberFormatException e) {
            return 4;
        }
    }

    /** At start (after a minute) and every hours(): only when a PIN file exists. */
    static void schedule() {
        int h = hours();
        if (h <= 0) return;
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "spv-sync-timer");
            t.setDaemon(true);
            return t;
        }).scheduleWithFixedDelay(() -> start("scheduled", false), 1, h * 60L, TimeUnit.MINUTES);
    }

    /** Keeps synchronizations from starting while the archive moves; false when one is running. */
    static boolean hold() {
        return RUNNING.compareAndSet(false, true);
    }

    static void release() {
        RUNNING.set(false);
    }

    /** false when a synchronization is already running. */
    static boolean start(String trigger, boolean byPerson) {
        if (!RUNNING.compareAndSet(false, true)) return false;
        Thread.ofPlatform().name("spv-sync").daemon().start(() -> {
            try {
                run(trigger, byPerson);
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
            } finally {
                progress = null;
                lastRun = Instant.now().toString();
                lastTrigger = trigger;
                RUNNING.set(false);
            }
        });
        return true;
    }

    private static void run(String trigger, boolean byPerson) throws Exception {
        lastError = null;
        if (!byPerson) {
            if (suspendedFile().isFile()) {
                lastError = "suspended";
                return;
            }
            if (FolderWatcher.envPin() == null) {
                lastError = "no_pin_file";
                return;
            }
        }
        Archive.Store store = Archive.store();
        Invoices.backfill();
        SpvSession session = SpvSession.get();
        boolean opened = !session.isOpen();
        progress = "Se deschide sesiunea cu cardul";
        if (opened && !session.openForSync(byPerson)) {
            String why = session.closedReason();
            lastError = why;
            if ("pin_refused".equals(why)) Files.writeString(suspendedFile().toPath(), Instant.now().toString());
            return;
        }
        Files.deleteIfExists(suspendedFile().toPath());
        session.hold(true);
        List<Archive.Message> fresh = new ArrayList<>();
        int failed = 0;
        try {
            HttpClient http = session.client();
            if (http == null) {
                lastError = "no_session";
                return;
            }
            progress = "Se citeste lista de mesaje SPV";
            JsonObject list = json(http, SpvService.BASE + "listaMesaje?zile=60");
            failed += take(http, store, "spv", SpvService.BASE, list, fresh);
            Set<String> cifs = new LinkedHashSet<>();
            for (String c : list.optString("cui").split("[,;\\s]+")) if (c.matches("\\d{2,13}")) cifs.add(c);
            String extra = System.getenv("ANAF_EFACTURA_CIF");
            if (extra != null) for (String c : extra.split("[,;\\s]+")) if (c.matches("\\d{2,13}")) cifs.add(c);
            for (String cif : cifs) {
                if (!session.isOpen()) break;
                progress = "Se citesc facturile electronice";
                try {
                    JsonObject invoices = json(http, EFACTURA + "listaMesajeFactura?zile=60&cif=" + cif);
                    failed += take(http, store, "efactura", EFACTURA, invoices, fresh);
                } catch (Exception e) {
                    failed++;   // no e-invoice rights for this tax code, or ANAF did not answer: the others go on
                }
            }
            if (!session.isOpen() && fresh.isEmpty() && failed == 0) lastError = session.closedReason();
        } finally {
            session.hold(false);
            if (opened) session.close("sync_done");
        }
        lastNew = fresh.size();
        lastFailed = failed;
        if (!fresh.isEmpty()) announce(fresh);
    }

    /** Downloads the list's messages that are not archived yet; returns how many could not be brought. */
    private static int take(HttpClient http, Archive.Store store, String source, String base, JsonObject list, List<Archive.Message> fresh) throws Exception {
        if (!(list.get("mesaje") instanceof JsonArray messages)) return 0;
        int failed = 0, n = 0;
        for (Object x : messages) {
            if (!(x instanceof JsonObject m)) continue;
            String id = m.optString("id");
            if (id.isEmpty() || store.has(source, id)) continue;
            if (!SpvSession.get().isOpen()) return failed + 1;
            progress = (source.equals("spv") ? "Mesaje SPV noi: " : "Facturi electronice noi: ") + (++n);
            try {
                HttpResponse<byte[]> res = http.send(HttpRequest.newBuilder(URI.create(base + "descarcare?id=" + id)).timeout(Duration.ofSeconds(90)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                String type = res.headers().firstValue("Content-Type").orElse("application/octet-stream");
                byte[] body = res.body();
                boolean document = body.length > 4 && (body[0] == '%' || body[0] == 'P');
                if (res.statusCode() != 200 || !document) {
                    failed++;
                    continue;
                }
                String created = Archive.normalDate(m.optString("data_creare"));
                String cif = m.optString("cif");
                String file = Archive.save(source, cif, source.equals("efactura") ? Invoices.folder(m.optString("tip")) : null, created, id, body);
                Archive.Message msg = new Archive.Message(source, id, cif, m.optString("tip"), m.optString("detalii"), m.optString("data_creare"), created,
                        m.optString("id_solicitare"), file, body[0] == '%' ? "application/pdf" : "application/zip",
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body)), body.length, Instant.now().toString());
                store.add(msg);
                if (source.equals("efactura")) {
                    Invoices.Invoice inv = Invoices.read(id, new File(Archive.dir(), file));
                    if (inv != null && store.invoice(id) == null) store.addInvoice(inv);
                    Invoices.ensurePdf(msg, inv);   // the PDF beside the ZIP, for reading it in the folder too
                }
                fresh.add(msg);
                Thread.sleep(250);   // gently with ANAF
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return failed + 1;
            } catch (Exception e) {
                failed++;
            }
        }
        return failed;
    }

    /**
     * A JSON answer. ANAF sometimes answers with an HTML page instead (the gateway setting up the session, an error
     * page, a certificate it does not know): asked once more, since the gateway's page comes only on the first call;
     * if it is still a page, its title and text say why, and the whole page is kept as spv-ultimul-raspuns.html in the
     * user's easyforme.ro folder.
     */
    static JsonObject json(HttpClient http, String url) throws Exception {
        HttpResponse<byte[]> res = null;
        String text = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).header("Accept", "application/json").GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) throw new java.io.IOException("ANAF " + res.statusCode() + " la " + where(res));
            text = new String(res.body(), StandardCharsets.UTF_8).strip();
            if (!text.startsWith("<")) break;
        }
        if (text.startsWith("<")) {
            File saved = new File(ro.incremental.anaf.common.AppDirs.dir(), "spv-ultimul-raspuns.html");
            try {
                Files.write(saved.toPath(), res.body());
            } catch (Exception ignored) {
                saved = null;
            }
            // the gateway's logout page: the card's certificate was accepted (the PIN too), but SPV does not know it
            if (where(res).contains("hangup") || text.toLowerCase(Locale.ROOT).contains("certificatul este inrolat"))
                throw new java.io.IOException("ANAF nu recunoaste certificatul pentru SPV (\"Utilizator neautorizat\"): PIN-ul a fost acceptat, dar certificatul"
                        + " nu este inrolat in Spatiul Privat Virtual. Inrolati-l din contul SPV, apoi sincronizati din nou."
                        + (saved != null ? " · raspunsul ANAF: " + saved.getPath() : ""));
            throw new java.io.IOException("ANAF a raspuns cu o pagina HTML, nu cu JSON (" + where(res) + "): " + pageText(text)
                    + (saved != null ? " · pagina intreaga: " + saved.getPath() : ""));
        }
        Object parsed = JsonParser.parse(text);
        if (!(parsed instanceof JsonObject o)) throw new java.io.IOException("ANAF: raspuns neasteptat");
        return o;
    }

    /** Where the answer came from after redirects, without the query (which can carry session data). */
    private static String where(HttpResponse<?> res) {
        URI u = res.uri();
        return u.getHost() + u.getPath();
    }

    /** The page's title and the start of its visible text. */
    static String pageText(String html) {
        java.util.regex.Matcher t = java.util.regex.Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(html);
        String title = t.find() ? t.group(1).replaceAll("\\s+", " ").strip() : "";
        String body = html.replaceAll("(?is)<(script|style|head)\\b.*?</\\1>", " ").replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replaceAll("\\s+", " ").strip();
        if (body.length() > 300) body = body.substring(0, 300) + "…";
        return (title.isEmpty() ? "" : "„" + title + "” ") + body;
    }

    // ------------------------------------------------------------------ telling the person and the webhooks

    private static void announce(List<Archive.Message> fresh) {
        long invoices = fresh.stream().filter(m -> m.source().equals("efactura")).count();
        long spv = fresh.size() - invoices;
        String text = (spv > 0 ? spv + (spv == 1 ? " mesaj nou" : " mesaje noi") + " in SPV" : "")
                + (spv > 0 && invoices > 0 ? ", " : "") + (invoices > 0 ? invoices + (invoices == 1 ? " factura electronica noua" : " facturi electronice noi") : "");
        Consumer<String> n = notifier;
        if (n != null) {
            try {
                n.accept(text);
            } catch (Exception ignored) {
            }
        }
        List<String> hooks = webhooks();
        if (hooks.isEmpty()) return;
        JsonObject body = new JsonObject();
        body.put("event", "spv.new_messages");
        body.put("count", fresh.size());
        body.put("text", text);
        JsonArray items = new JsonArray();
        for (Archive.Message m : fresh) {
            JsonObject o = new JsonObject();
            o.put("source", m.source());
            o.put("id", m.id());
            o.put("tip", m.tip());
            o.put("cif", m.cif());
            o.put("data_creare", m.createdAt());
            o.put("detalii", m.detalii());
            items.add(o);
        }
        body.put("messages", items);
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpClient plain = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();   // never the card's client
        for (String url : hooks) {
            try {
                HttpResponse<Void> res = plain.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(), HttpResponse.BodyHandlers.discarding());
                if (res.statusCode() >= 300) System.err.println("SPV webhook: " + host(url) + " a raspuns " + res.statusCode());
            } catch (Exception e) {
                System.err.println("SPV webhook: " + host(url) + " nu a raspuns (" + e.getClass().getSimpleName() + ")");
            }
        }
    }

    /** webhooks.txt in the user's easyforme.ro folder (or ANAF_WEBHOOKS_FILE): one http(s) URL per line, # for comments. */
    static List<String> webhooks() {
        String env = System.getenv("ANAF_WEBHOOKS_FILE");
        File f = env != null && !env.isBlank() ? new File(env.trim()) : new File(ro.incremental.anaf.common.AppDirs.dir(), "webhooks.txt");
        List<String> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try {
            for (String line : Files.readAllLines(f.toPath())) {
                String l = line.strip();
                if (l.toLowerCase(Locale.ROOT).matches("https?://\\S+")) out.add(l);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static String host(String url) {
        try {
            return URI.create(url).getHost();
        } catch (Exception e) {
            return "?";
        }
    }

    private static File suspendedFile() {
        return new File(ro.incremental.anaf.common.AppDirs.dir(), "spv-sync-suspended");
    }
}
