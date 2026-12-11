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
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Mirror of what ANAF publishes on static.anaf.ro for DUKIntegrator, kept under lib/ with ANAF's own paths.
 *
 *   lib/static/10/Anaf/...   one file per URL, byte for byte as ANAF serves it
 *   lib/history/...          an earlier copy of a URL that ANAF later overwrote (name@date_sha8.ext)
 *   lib/catalog.xml          every file: url, sha256, size, Last-Modified, when first seen and last checked,
 *                            the manifests and pages that list it, and the copies kept in lib/history
 *
 * Sources: the DUKIntegrator manifests update1, update3, update4 and update5 (versiuni.xml) and every file they list,
 * with every numbered version folder beside each listed folder (update5/D300, D300_1 ... D300_27); and the declaration
 * pages under Declaratii_R (descarcare_declaratii.htm and every page it links) with every file they link: smart PDFs
 * (soft A), validator zips (soft J), structure and validation documents, XSD schemas.
 *
 * Only static.anaf.ro is contacted. Nothing is deleted: a file ANAF removes stays, marked "gone".
 */
public final class AnafMirror {

    static final String ORIGIN = "https://static.anaf.ro/";
    static final List<String> MANIFESTS = List.of("update1", "update3", "update4", "update5").stream()
            .map(u -> "static/10/Anaf/" + u + "/versiuni.xml").toList();
    static final String PAGES_DIR = "static/10/Anaf/Declaratii_R/";
    static final String PAGES_INDEX = PAGES_DIR + "descarcare_declaratii.htm";
    /** ANAF's own DUKIntegrator page (the Windows kit with Java included). */
    static final String DUK_DIR = "static/DUKIntegrator/";
    static final String DUK_INDEX = DUK_DIR + "DUKIntegrator.htm";
    /** ANAF's list of all forms: it also links pages that descarcare_declaratii.htm does not (Z015, Z017...). */
    static final String ALL_FORMS_INDEX = "static/10/Anaf/AsistentaContribuabili_r/toate_formularele.htm";
    static final Pattern FILE_EXT = Pattern.compile("(?i).*\\.(pdf|zip|xsd|xml|xlsx?|docx?|odt|ods|csv|txt|rar|7z|jar|chm|cfg|properties|rtf|exe|msi)$");
    static final Pattern URL_TEXT = Pattern.compile("(?i)https?://static\\.anaf\\.ro/.+");
    static final Pattern LINK = Pattern.compile("(?is)<a\\b[^>]*?href\\s*=\\s*[\"']([^\"'#]+)[\"'][^>]*>(.*?)</a>");
    /**
     * Files ANAF serves but no manifest or page links any more, found elsewhere: the DUKIntegrator source of
     * 2014-05-05 (named in a fork of this project, IncrementalCommunity/easyforme-app by jemish-virani).
     */
    static final List<String> KNOWN_UNLINKED = List.of("static/10/Anaf/Declaratii_R/AplicatiiDec/src_20140505.zip");
    /** Numbered folders past the last one known: how many misses in a row end the search. */
    static final int PROBE_MISSES = 5;
    static final int THREADS = 8;

    /** One mirrored URL (Catalog.FileEntry), and whether this run wants it fetched. */
    static final class Entry extends Catalog.FileEntry {
        volatile boolean wanted;
    }

    /** A numbered-folder series: update5/D300 + D300Validator.jar, folders D300, D300_1 ... */
    static final class Series {
        final String root, stem, sep, name;
        int max = -1;

        Series(String root, String stem, String sep, String name) {
            this.root = root;
            this.stem = stem;
            this.sep = sep;
            this.name = name;
        }
    }

    final File lib;
    final File root;
    final File catalogFile;
    final boolean recheck;
    final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(30))
            .build();
    final String now = DateTimeFormatter.ISO_INSTANT.format(Instant.now().truncatedTo(ChronoUnit.SECONDS));
    /** lower-cased path -> entry (ANAF's server ignores case, and so does a Mac's file system) */
    final Map<String, Entry> entries = new ConcurrentHashMap<>();
    final Map<String, Catalog.CurrentForm> manifestForms = new TreeMap<>();
    String integrator;
    String synced;
    String about;
    final AtomicInteger downloaded = new AtomicInteger(), changed = new AtomicInteger(),
            unchanged = new AtomicInteger(), missing = new AtomicInteger(), failures = new AtomicInteger();
    /** How the unchanged files were confirmed: by headers alone (304, or a HEAD with the same Last-Modified and size),
     * or by downloading them again and comparing the sha256; and how many bytes this run downloaded. */
    final AtomicInteger sameByHeaders = new AtomicInteger(), sameByContent = new AtomicInteger();
    final java.util.concurrent.atomic.AtomicLong bytesDownloaded = new java.util.concurrent.atomic.AtomicLong();

    public AnafMirror(File root, boolean recheck) throws IOException {
        this.root = root;
        this.lib = new File(root, "lib");
        this.catalogFile = new File(lib, Catalog.FILE_NAME);
        this.recheck = recheck;
        if (catalogFile.exists()) load();
    }

    private void load() throws IOException {
        Catalog old = Catalog.read(catalogFile);
        for (Catalog.FileEntry f : old.files) {
            Entry e = new Entry();
            e.path = f.path;
            e.firstSeen = f.firstSeen;
            e.sha256 = f.sha256;
            e.size = f.size;
            e.lastChanged = f.lastChanged;
            e.lastModified = f.lastModified;
            e.status = f.status;
            e.httpStatus = f.httpStatus;
            e.lastChecked = f.lastChecked;
            e.sources.addAll(f.sources);
            for (String l : f.labels) e.labels.add(unescapeHtml(l));
            e.copies.addAll(f.copies);
            entries.put(e.path.toLowerCase(Locale.ROOT), e);
        }
        manifestForms.putAll(old.current);
        integrator = old.integratorVersion;
        synced = old.synced;
        about = old.about;
    }

    // ---------------------------------------------------------------- run

    public String sync() throws Exception {
        synced = now;
        // Drop any old ANAF WAF rejection pages restored from an earlier mirror image for missing links.
        for (Entry e : entries.values()) {
            if ("missing".equals(e.status)) {
                deleteRejectionPage(new File(lib, e.path));
                clearMissing(e);
            }
        }
        Map<String, Series> series = new LinkedHashMap<>();

        // 1. Manifests and every file they list.
        for (String m : MANIFESTS) {
            Entry e = fetch(m, "manifest", null, true, false);
            if (e == null || !"ok".equals(e.status)) continue;
            Document xml = parseXml(new File(lib, e.path));
            String manifestName = m.split("/")[3];
            for (String text : leafTexts(xml.getDocumentElement())) {
                if (!URL_TEXT.matcher(text).matches()) continue;
                String p = pathOf(text);
                if (p == null) continue;
                rememberSeries(series, p);
                want(p, "manifest:" + manifestName, null);
            }
            if (manifestName.equals("update5")) readCurrent(xml);
        }
        // Folders of jars this repository held in the past that the manifests no longer list.
        for (String form : knownLegacyForms()) {
            for (String name : List.of(form + "Validator.jar", form + "Pdf.jar", form + "IstoriaVersiunilor.txt")) {
                rememberSeries(series, "static/10/Anaf/update5/" + form + "/" + name);
            }
        }

        for (String p : KNOWN_UNLINKED) want(p, "known-unlinked", null);

        // 2. Declaration pages, crawled from the index, and every file they link.
        System.out.println("ANAF mirror: crawling the declaration pages");
        crawlPages();

        // 3. Everything the manifests and pages list.
        System.out.println("ANAF mirror: fetching what the manifests and pages list");
        runAll(entries.values().stream().filter(e -> e.wanted)
                .map(e -> (Job) () -> fetch(e.path, null, null, mustRefresh(e), false)).toList());

        System.out.println("ANAF mirror: fetching catalog files missing from lib/");
        // 3b. Whatever the catalog holds that is not in lib/ yet (a fresh clone, or a runner without the last mirror
        // image): fetched again from the address the catalog records.
        runAll(entries.values().stream().filter(e -> "ok".equals(e.status) && !new File(lib, e.path).exists())
                .map(e -> (Job) () -> fetch(e.path, null, null, false, false)).toList());

        // 4. Every numbered folder of each series, current or historical.
        System.out.println("ANAF mirror: probing " + series.size() + " folder series");
        runAll(series.values().stream().map(s -> (Job) () -> probeSeries(s)).toList());

        writeCatalog();
        String summary = "ANAF mirror: " + downloaded + " new, " + changed + " changed (old copy kept in lib/history), "
                + unchanged + " unchanged, " + missing + " missing on ANAF; " + entries.size() + " files in lib/catalog.xml";
        summary += "; " + kb(bytesDownloaded.get()) + " downloaded, " + sameByHeaders + " unchanged by headers alone, "
                + sameByContent + " downloaded again to find them unchanged";
        if (failures.get() > 0) summary += "; " + failures + " downloads failed, run again to retry them";
        return summary;
    }

    public int verify() throws Exception {
        int bad = 0, n = 0;
        long last = System.currentTimeMillis();
        for (Entry e : entries.values()) {
            n++;
            if (System.currentTimeMillis() - last > 20_000) {
                last = System.currentTimeMillis();
                System.out.println("ANAF mirror verify: " + n + "/" + entries.size() + " files, " + bad + " bad so far");
            }
            if ("missing".equals(e.status)) continue;
            File f = new File(lib, e.path);
            if (!f.exists()) {
                System.err.println("missing locally: " + e.path);
                bad++;
                continue;
            }
            if (!sha256(f).equals(e.sha256)) {
                System.err.println("sha256 differs: " + e.path);
                bad++;
            }
            for (Catalog.Copy h : e.copies) {
                File hf = new File(lib, h.path());
                if (!hf.exists() || !sha256(hf).equals(h.sha256())) {
                    System.err.println("history copy bad: " + h.path());
                    bad++;
                }
            }
        }
        return bad;
    }

    private void readCurrent(Document xml) {
        Element decls = first(xml.getDocumentElement(), "declaratii");
        if (decls != null) {
            for (Element d : children(decls)) {
                manifestForms.put(d.getTagName(), new Catalog.CurrentForm(d.getTagName(), text(d, "versiuneJ"),
                        text(d, "versiuneP"), pathOf(text(d, "JURL")), pathOf(text(d, "PURL")), pathOf(text(d, "DURL"))));
            }
        }
        Element integ = first(xml.getDocumentElement(), "integrator");
        if (integ != null) integrator = text(integ, "versiune");
    }

    // ---------------------------------------------------------------- discovery

    /** update5/D300_27/D300Validator.jar -> series update5/D300 + D300Validator.jar, highest number 27 */
    static void rememberSeries(Map<String, Series> series, String path) {
        Matcher m = Pattern.compile("^(static/10/Anaf/update\\d+/)([^/]+)/([^/]+)$").matcher(path);
        if (!m.matches()) return;
        String rootDir = m.group(1), dir = m.group(2), name = m.group(3);
        String stem, sep;
        int n;
        Matcher numbered = Pattern.compile("^(.+)_(\\d+)$").matcher(dir);
        Matcher shared = Pattern.compile("^([a-z]+)(\\d+)$").matcher(dir);   // ss8, zz9, dd5, cc2: numbered without "_"
        if (numbered.matches()) {
            stem = numbered.group(1);
            sep = "_";
            n = Integer.parseInt(numbered.group(2));
        } else if (shared.matches()) {
            stem = shared.group(1);
            sep = "";
            n = Integer.parseInt(shared.group(2));
        } else {
            stem = dir;
            sep = "_";
            n = 0;
        }
        String key = (rootDir + stem + "|" + name).toLowerCase(Locale.ROOT);
        Series s = series.computeIfAbsent(key, k -> new Series(rootDir, stem, sep, name));
        if (n > s.max) s.max = n;
    }

    void probeSeries(Series s) throws Exception {
        int misses = 0;
        for (int i = 0; ; i++) {
            String dir = i == 0 ? s.stem : s.stem + s.sep + i;
            String p = s.root + dir + "/" + s.name;
            Entry known = entries.get(p.toLowerCase(Locale.ROOT));
            boolean current = known != null && known.sources.stream().anyMatch(x -> x.startsWith("manifest:"));
            Entry e = (known != null && "ok".equals(known.status) && !recheck && !current)
                    ? known : fetch(p, "numbered-folder", null, current || recheck, true);
            if (e != null && ("ok".equals(e.status) || "gone".equals(e.status))) {
                misses = 0;
            } else if (i > s.max && ++misses >= PROBE_MISSES) {
                break;
            }
            if (i > s.max + 500) break;   // never loop without end
        }
    }

    void crawlPages() throws Exception {
        Deque<String> queue = new ArrayDeque<>(List.of(PAGES_INDEX, DUK_INDEX, ALL_FORMS_INDEX));
        Set<String> seen = new HashSet<>();
        while (!queue.isEmpty()) {
            List<String> batch = new ArrayList<>();
            while (!queue.isEmpty()) {
                String p = queue.poll();
                if (seen.add(p.toLowerCase(Locale.ROOT))) batch.add(p);
            }
            Set<String> found = ConcurrentHashMap.newKeySet();
            runAll(batch.stream().map(page -> (Job) () -> {
                Entry e = fetch(page, "page", null, true, false);
                if (e == null || !"ok".equals(e.status)) return;
                // a few pages are not valid UTF-8: decode leniently, links are ASCII
                String html = new String(Files.readAllBytes(new File(lib, e.path).toPath()), StandardCharsets.UTF_8);
                String pageName = page.startsWith(PAGES_DIR) ? page.substring(PAGES_DIR.length()) : page;
                Matcher m = LINK.matcher(html);
                while (m.find()) {
                    String href = m.group(1).trim().replace(" ", "%20");
                    String url;
                    try {
                        url = new URI(ORIGIN + page).resolve(href).toString();
                    } catch (Exception ex) {
                        continue;
                    }
                    String p = pathOf(url);
                    if (p == null) continue;
                    String label = unescapeHtml(m.group(2).replaceAll("<[^>]+>", " ")).replaceAll("\\s+", " ").trim();
                    String lower = p.toLowerCase(Locale.ROOT);
                    // every page under Declaratii_R (subfolders too: situatiifinanciare/...) and under static/DUKIntegrator
                    if ((lower.startsWith(PAGES_DIR.toLowerCase(Locale.ROOT)) || lower.startsWith(DUK_DIR.toLowerCase(Locale.ROOT)))
                            && lower.matches(".*\\.html?$")) {
                        found.add(p);
                    } else if (FILE_EXT.matcher(p).matches()) {
                        want(p, "page:" + pageName, label);
                    }
                }
            }).toList());
            queue.addAll(found);
        }
    }

    /** Form folders this repository held jars for (lib/*Validator.jar now and in git history). */
    Set<String> knownLegacyForms() {
        Set<String> names = new TreeSet<>();
        Pattern jar = Pattern.compile("^(?:lib/)?([A-Za-z0-9]+?)(Validator|Pdf)\\.jar$");
        File[] here = lib.listFiles();
        if (here != null) for (File f : here) {
            Matcher m = jar.matcher(f.getName());
            if (m.matches()) names.add(m.group(1));
        }
        try {
            Process proc = new ProcessBuilder("git", "log", "--all", "--name-only", "--format=", "--", "lib/*.jar")
                    .directory(root).redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    Matcher m = jar.matcher(line.trim());
                    if (m.matches()) names.add(m.group(1));
                }
            }
            proc.waitFor();
        } catch (Exception ignored) {
            // not a git checkout
        }
        return names;
    }

    /**
     * Jars this repository held in the flat lib/ folder before the mirror (git history, or left in the working tree).
     * A copy that matches no mirrored file is kept under lib/history beside the folder ANAF served it from.
     */
    public String importLegacy() throws Exception {
        Map<String, String> byName = new HashMap<>();
        for (Entry e : entries.values()) {
            if (e.path.endsWith(".jar") && e.sources.stream().anyMatch(s -> s.startsWith("manifest:update5"))) {
                byName.put(e.path.substring(e.path.lastIndexOf('/') + 1), e.path);
            }
        }
        Set<String> knownSha = new HashSet<>();
        for (Entry e : entries.values()) {
            if (e.sha256 != null) knownSha.add(e.sha256);
            for (Catalog.Copy h : e.copies) knownSha.add(h.sha256());
        }

        record Candidate(String name, String date, String source, String blob, File file) {
        }
        List<Candidate> candidates = new ArrayList<>();
        Process proc = new ProcessBuilder("git", "log", "--all", "--format=C %H %cI", "--raw", "--no-abbrev", "--", "lib/*.jar")
                .directory(root).start();
        Pattern raw = Pattern.compile("^:\\d+ \\d+ [0-9a-f]+ ([0-9a-f]+) [AM]\\t(lib/[^/]+\\.jar)$");
        try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line, commit = null, date = null;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("C ")) {
                    String[] p = line.split(" ");
                    commit = p[1];
                    date = p[2].substring(0, 10);
                    continue;
                }
                Matcher m = raw.matcher(line);
                if (m.matches() && commit != null) {
                    candidates.add(new Candidate(m.group(2).substring(4), date, "git:" + commit.substring(0, 12), m.group(1), null));
                }
            }
        }
        proc.waitFor();
        File[] here = lib.listFiles(f -> f.isFile() && f.getName().endsWith(".jar"));
        if (here != null) for (File f : here) {
            String date = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(f.lastModified()).atZone(ZoneOffset.UTC));
            candidates.add(new Candidate(f.getName(), date, "working-tree", null, f));
        }

        int kept = 0, matched = 0;
        Pattern formJar = Pattern.compile("^([A-Za-z0-9]+?)(Validator|Pdf)\\.jar$");
        for (Candidate c : candidates) {
            byte[] bytes = c.file != null ? Files.readAllBytes(c.file.toPath()) : gitBlob(c.blob);
            String sha = hex(MessageDigest.getInstance("SHA-256").digest(bytes));
            if (!knownSha.add(sha)) {
                matched++;
                continue;
            }
            String path = byName.get(c.name);
            if (path == null) {
                Matcher m = formJar.matcher(c.name);
                path = m.matches() ? "static/10/Anaf/update5/" + m.group(1) + "/" + c.name : "static/10/Anaf/update5/" + c.name;
            }
            Entry e = entries.containsKey(path.toLowerCase(Locale.ROOT)) ? entries.get(path.toLowerCase(Locale.ROOT)) : entry(path);
            if (e.status == null) {
                e.status = "gone";
                e.lastChecked = now;
            }
            String base = c.name.substring(0, c.name.length() - 4);
            String dir = path.substring(0, path.lastIndexOf('/'));
            String hpath = "history/" + dir + "/" + base + "@" + c.date + "_" + sha.substring(0, 8) + ".jar";
            File h = new File(lib, hpath);
            h.getParentFile().mkdirs();
            Files.write(h.toPath(), bytes);
            e.copies.add(new Catalog.Copy(hpath, sha, bytes.length, null, c.date, c.source));
            kept++;
        }
        writeCatalog();
        return "ANAF mirror: " + candidates.size() + " jars from this repository's past; " + matched
                + " already in the mirror, " + kept + " kept in lib/history";
    }

    private byte[] gitBlob(String blob) throws Exception {
        Process p = new ProcessBuilder("git", "cat-file", "blob", blob).directory(root).start();
        byte[] out;
        try (InputStream in = p.getInputStream()) {
            out = in.readAllBytes();
        }
        p.waitFor();
        return out;
    }

    // ---------------------------------------------------------------- files

    static String pathOf(String url) {
        if (url == null) return null;
        try {
            URI u = new URI(url.trim().replace(" ", "%20").replace('\\', '/'));
            if (u.getHost() == null || !u.getHost().equalsIgnoreCase("static.anaf.ro")) return null;
            String p = u.getPath() == null ? null : u.getPath().replaceFirst("^/+", "");
            if (p == null || p.isEmpty() || p.endsWith("/") || p.contains("..")) return null;
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    synchronized Entry entry(String path) {
        return entries.computeIfAbsent(path.toLowerCase(Locale.ROOT), k -> {
            Entry e = new Entry();
            e.path = path;
            e.firstSeen = now;
            return e;
        });
    }

    void want(String path, String source, String label) {
        Entry e = entry(path);
        synchronized (e) {
            e.wanted = true;
            if (source != null) e.sources.add(source);
            if (label != null && !label.isEmpty()) e.labels.add(label);
        }
    }

    boolean mustRefresh(Entry e) {
        return recheck || !"ok".equals(e.status)
                || e.sources.stream().anyMatch(s -> s.startsWith("manifest:") || s.equals("page") || s.equals("manifest"));
    }

    /**
     * Downloads one URL into lib/path. With refresh=false a file already mirrored is left alone.
     * probe=true: a 404 is not recorded (a numbered folder that does not exist).
     */
    Entry fetch(String path, String source, String label, boolean refresh, boolean probe) throws Exception {
        Entry known = entries.get(path.toLowerCase(Locale.ROOT));
        if (!(probe && known == null)) {
            known = entry(path);
            synchronized (known) {
                if (source != null) known.sources.add(source);
                if (label != null && !label.isEmpty()) known.labels.add(label);
            }
        }
        File target = new File(lib, known != null ? known.path : path);
        if (known != null && "ok".equals(known.status) && target.exists() && !refresh) return known;
        // already checked by this run (a manifest file is wanted in step 3 and probed again in step 4)
        if (known != null && "ok".equals(known.status) && target.exists() && now.equals(known.lastChecked)) return known;

        String encoded = Arrays.stream(path.split("/"))
                .map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
        HttpRequest.Builder req = HttpRequest.newBuilder(new URI(ORIGIN + encoded))
                .timeout(Duration.ofMinutes(5))
                .header("User-Agent", "declaratii-anaf mirror");
        if (known != null && known.lastModified != null && target.exists()) {
            req.header("If-Modified-Since", known.lastModified);
            // headers first: a file already mirrored is downloaded again only when ANAF says it changed, whether or not
            // the server honours If-Modified-Since on a GET
            if ("ok".equals(known.status) && unchangedByHeaders(req, known)) {
                synchronized (known) {
                    known.lastChecked = now;
                }
                unchanged.incrementAndGet();
                sameByHeaders.incrementAndGet();
                return known;
            }
        }

        lib.mkdirs();
        Path tmp = Files.createTempFile(lib.toPath(), "anaf", ".part");
        try {
            HttpResponse<Path> resp = null;
            for (int attempt = 1; attempt <= 4; attempt++) {
                try {
                    resp = http.send(req.build(), HttpResponse.BodyHandlers.ofFile(tmp));
                    if (resp.statusCode() < 500) break;
                } catch (IOException ex) {
                    if (attempt == 4) {
                        failures.incrementAndGet();
                        System.err.println("ANAF mirror: " + path + ": " + ex);
                        return known;
                    }
                }
                Thread.sleep(2000L * attempt);
            }
            int code = resp.statusCode();
            if (code == 200) bytesDownloaded.addAndGet(Files.size(tmp));
            if (code == 304) {
                sameByHeaders.incrementAndGet();
                synchronized (known) {
                    known.lastChecked = now;
                    known.status = "ok";
                }
                unchanged.incrementAndGet();
                return known;
            }
            if (code == 404 || code == 410 || code == 403) {
                if (probe && known == null) return null;
                synchronized (known) {
                    deleteRejectionPage(target);
                    known.lastChecked = now;
                    known.status = target.exists() ? "gone" : "missing";
                    known.httpStatus = code;
                    if ("missing".equals(known.status)) clearMissing(known);
                }
                if ("missing".equals(known.status)) missing.incrementAndGet();
                return known;
            }
            if (code != 200) {
                failures.incrementAndGet();
                System.err.println("ANAF mirror: HTTP " + code + " for " + path);
                return known;
            }
            // ANAF's firewall answers some bad links (e.g. ".../AplicatiiDec/.xsd") with 200 and a "Request Rejected"
            // page that changes on every request: that is a dead link, not a file
            if (Files.size(tmp) < 4096 && Files.readString(tmp, StandardCharsets.ISO_8859_1).contains("The requested URL was rejected")) {
                if (known == null) return null;
                synchronized (known) {
                    File old = new File(lib, known.path);
                    deleteRejectionPage(old);   // an earlier sync kept the rejection page as if it were the file
                    known.status = old.exists() ? "gone" : "missing";
                    known.httpStatus = code;
                    known.lastChecked = now;
                    if ("missing".equals(known.status)) clearMissing(known);
                }
                missing.incrementAndGet();
                return known;
            }

            if (known == null) {
                known = entry(path);
                synchronized (known) {
                    if (source != null) known.sources.add(source);
                }
            }
            String sha = sha256(tmp.toFile());
            String lastModified = resp.headers().firstValue("Last-Modified").orElse(null);
            synchronized (known) {
                target = new File(lib, known.path);
                if (target.exists() && known.sha256 == null) known.sha256 = sha256(target);
                if (target.exists() && sha.equals(known.sha256)) {
                    unchanged.incrementAndGet();
                    sameByContent.incrementAndGet();
                } else {
                    if (target.exists()) {
                        keepHistory(known, target);
                        changed.incrementAndGet();
                        System.out.println("  ~ " + path + " (" + kb(tmp.toFile().length()) + ", changed; old copy kept)");
                    } else {
                        downloaded.incrementAndGet();
                        System.out.println("  + " + path + " (" + kb(tmp.toFile().length()) + (sha.equals(known.sha256) ? ", restored" : "") + ")");
                    }
                    // a file missing here but with the catalog's content (a runner restored from an older image) is
                    // a restore, not a change on ANAF's side: its lastChanged stays
                    boolean sameAsCatalog = sha.equals(known.sha256);
                    target.getParentFile().mkdirs();
                    Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    readableByAll(target);
                    known.sha256 = sha;
                    known.size = target.length();
                    if (!sameAsCatalog || known.lastChanged == null) known.lastChanged = now;
                }
                if (lastModified != null) known.lastModified = lastModified;
                known.status = "ok";
                known.httpStatus = null;
                known.lastChecked = now;
            }
            return known;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * A HEAD request with the GET's headers: true when ANAF answers 304, or 200 with the Last-Modified and size the
     * catalog already records. Anything else (an error, a 404, other headers) leaves the decision to the GET.
     */
    boolean unchangedByHeaders(HttpRequest.Builder get, Entry known) {
        try {
            HttpResponse<Void> head = http.send(get.copy().method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
            if (head.statusCode() == 304) return true;
            if (head.statusCode() != 200) return false;
            String lastModified = head.headers().firstValue("Last-Modified").orElse(null);
            long length = head.headers().firstValueAsLong("Content-Length").orElse(-1);
            return known.lastModified.equals(lastModified) && known.size != null && length == known.size;
        } catch (Exception e) {
            return false;
        }
    }

    private static void deleteRejectionPage(File f) throws IOException {
        if (f.isFile() && Files.size(f.toPath()) < 4096
                && Files.readString(f.toPath(), StandardCharsets.ISO_8859_1).contains("The requested URL was rejected")) {
            Files.delete(f.toPath());
        }
    }

    private static void clearMissing(Entry e) {
        e.sha256 = null;
        e.size = null;
        e.lastChanged = null;
    }

    /** Temporary files are created owner-only; a mirrored file is readable by everyone, like the rest of lib/. */
    static void readableByAll(File f) {
        try {
            Files.setPosixFilePermissions(f.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // not a POSIX file system
        }
    }

    /** Keeps the copy ANAF is about to replace: lib/history/folder/name@date_sha8.ext */
    void keepHistory(Entry e, File current) throws Exception {
        String date = e.lastModified != null
                ? DateTimeFormatter.ISO_LOCAL_DATE.format(ZonedDateTime.parse(e.lastModified, DateTimeFormatter.RFC_1123_DATE_TIME)
                .withZoneSameInstant(ZoneOffset.UTC))
                : now.substring(0, 10);
        String sha = e.sha256 != null ? e.sha256 : sha256(current);
        String name = current.getName();
        int dot = name.lastIndexOf('.');
        String stamped = dot > 0 ? name.substring(0, dot) + "@" + date + "_" + sha.substring(0, 8) + name.substring(dot)
                : name + "@" + date + "_" + sha.substring(0, 8);
        String dir = e.path.contains("/") ? e.path.substring(0, e.path.lastIndexOf('/')) : "";
        String hpath = "history/" + dir + "/" + stamped;
        File h = new File(lib, hpath);
        h.getParentFile().mkdirs();
        Files.move(current.toPath(), h.toPath(), StandardCopyOption.REPLACE_EXISTING);
        e.copies.add(new Catalog.Copy(hpath, sha, h.length(), e.lastModified, now, "anaf"));
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(f.toPath())) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    /** Link text as a reader sees it: &#259; is ă, &nbsp; a space. */
    static String unescapeHtml(String s) {
        s = Pattern.compile("&#(\\d+);").matcher(s).replaceAll(m -> Matcher.quoteReplacement(
                new String(Character.toChars(Integer.parseInt(m.group(1))))));
        s = Pattern.compile("&#[xX]([0-9a-fA-F]+);").matcher(s).replaceAll(m -> Matcher.quoteReplacement(
                new String(Character.toChars(Integer.parseInt(m.group(1), 16)))));
        String[][] named = {{"nbsp", " "}, {"amp", "&"}, {"lt", "<"}, {"gt", ">"}, {"quot", "\""}, {"apos", "'"},
                {"acirc", "â"}, {"Acirc", "Â"}, {"icirc", "î"}, {"Icirc", "Î"}, {"abreve", "ă"}, {"Abreve", "Ă"},
                {"scedil", "ş"}, {"Scedil", "Ş"}, {"tcedil", "ţ"}, {"Tcedil", "Ţ"}};
        for (String[] n : named) s = s.replace("&" + n[0] + ";", n[1]);
        return s;
    }

    interface Job {
        void run() throws Exception;
    }

    void runAll(Collection<Job> jobs) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        int total = jobs.size();
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicLong lastReport = new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        for (Job job : jobs) {
            pool.submit(() -> {
                try {
                    job.run();
                } catch (Throwable t) {
                    failures.incrementAndGet();
                    System.err.println("ANAF mirror: " + t);
                }
                // a progress line at most every 20 seconds, so a long run (CI logs) never looks stuck
                int n = done.incrementAndGet();
                long nowMs = System.currentTimeMillis(), last = lastReport.get();
                if (n == total || (nowMs - last > 20_000 && lastReport.compareAndSet(last, nowMs))) {
                    System.out.println("ANAF mirror: " + n + "/" + total + " checked; " + downloaded + " new, " + changed
                            + " changed, " + unchanged + " unchanged, " + missing + " missing, " + failures + " failed");
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(12, TimeUnit.HOURS);
    }

    private static String kb(long bytes) {
        return bytes >= 1 << 20 ? String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0) : (bytes + 1023) / 1024 + " KB";
    }

    // ---------------------------------------------------------------- XML helpers

    static Document parseXml(File f) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setExpandEntityReferences(false);
        return dbf.newDocumentBuilder().parse(f);
    }

    static List<String> leafTexts(Element root) {
        List<String> out = new ArrayList<>();
        Deque<Element> stack = new ArrayDeque<>(List.of(root));
        while (!stack.isEmpty()) {
            Element e = stack.pop();
            List<Element> kids = children(e);
            if (kids.isEmpty()) {
                String t = e.getTextContent().trim();
                if (!t.isEmpty()) out.add(t);
            } else {
                stack.addAll(kids);
            }
        }
        return out;
    }

    static List<Element> children(Element e) {
        List<Element> out = new ArrayList<>();
        NodeList nl = e.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) if (nl.item(i).getNodeType() == Node.ELEMENT_NODE) out.add((Element) nl.item(i));
        return out;
    }

    static Element first(Element parent, String name) {
        for (Element c : children(parent)) if (c.getTagName().equals(name)) return c;
        return null;
    }

    static String text(Element parent, String name) {
        Element c = first(parent, name);
        return c == null ? "" : c.getTextContent().trim();
    }

    // ---------------------------------------------------------------- outputs

    void writeCatalog() throws IOException {
        Catalog c = new Catalog();
        if (about != null) c.about = about;
        c.synced = synced != null ? synced : now;
        c.integratorVersion = integrator;
        c.current.putAll(manifestForms);
        c.files.addAll(entries.values());
        c.write(catalogFile);
    }

}
