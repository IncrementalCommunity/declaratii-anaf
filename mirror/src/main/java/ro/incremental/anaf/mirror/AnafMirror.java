package ro.incremental.anaf.mirror;

import org.json.JSONArray;
import org.json.JSONObject;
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
 *   lib/catalog.json         every file: url, sha256, size, Last-Modified, when first seen and last checked,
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
    static final Pattern FILE_EXT = Pattern.compile("(?i).*\\.(pdf|zip|xsd|xml|xlsx?|docx?|txt|rar|jar|chm|cfg|properties|rtf)$");
    static final Pattern URL_TEXT = Pattern.compile("(?i)https?://static\\.anaf\\.ro/.+");
    static final Pattern LINK = Pattern.compile("(?is)<a\\b[^>]*?href\\s*=\\s*[\"']([^\"'#]+)[\"'][^>]*>(.*?)</a>");
    /** Numbered folders past the last one known: how many misses in a row end the search. */
    static final int PROBE_MISSES = 5;
    static final int THREADS = 8;

    /** One mirrored URL. */
    static final class Entry {
        String path, url, firstSeen, sha256, lastChanged, lastModified, status, lastChecked;
        Long size;
        Integer httpStatus;
        final TreeSet<String> sources = new TreeSet<>();
        final TreeSet<String> labels = new TreeSet<>();
        final List<Map<String, Object>> history = new ArrayList<>();
        volatile boolean wanted;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", path);
            m.put("url", url);
            m.put("sources", new ArrayList<>(sources));
            if (!labels.isEmpty()) m.put("labels", new ArrayList<>(labels));
            m.put("firstSeen", firstSeen);
            if (sha256 != null) m.put("sha256", sha256);
            if (size != null) m.put("size", size);
            if (lastChanged != null) m.put("lastChanged", lastChanged);
            if (lastModified != null) m.put("lastModified", lastModified);
            if (status != null) m.put("status", status);
            if (httpStatus != null) m.put("httpStatus", httpStatus);
            if (lastChecked != null) m.put("lastChecked", lastChecked);
            if (!history.isEmpty()) m.put("history", history);
            return m;
        }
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
    final Map<String, Map<String, Object>> manifestForms = new TreeMap<>();
    Map<String, Object> integrator;
    String synced;
    final AtomicInteger downloaded = new AtomicInteger(), changed = new AtomicInteger(),
            unchanged = new AtomicInteger(), missing = new AtomicInteger(), failures = new AtomicInteger();

    public AnafMirror(File root, boolean recheck) throws IOException {
        this.root = root;
        this.lib = new File(root, "lib");
        this.catalogFile = new File(lib, "catalog.json");
        this.recheck = recheck;
        if (catalogFile.exists()) load();
    }

    private void load() throws IOException {
        JSONObject old = new JSONObject(Files.readString(catalogFile.toPath(), StandardCharsets.UTF_8));
        JSONArray files = old.getJSONArray("files");
        for (int i = 0; i < files.length(); i++) {
            JSONObject j = files.getJSONObject(i);
            Entry e = new Entry();
            e.path = j.getString("path");
            e.url = j.optString("url", ORIGIN + e.path);
            e.firstSeen = j.optString("firstSeen", null);
            e.sha256 = j.optString("sha256", null);
            e.size = j.has("size") ? j.getLong("size") : null;
            e.lastChanged = j.optString("lastChanged", null);
            e.lastModified = j.optString("lastModified", null);
            e.status = j.optString("status", null);
            e.httpStatus = j.has("httpStatus") ? j.getInt("httpStatus") : null;
            e.lastChecked = j.optString("lastChecked", null);
            JSONArray s = j.optJSONArray("sources");
            if (s != null) for (int k = 0; k < s.length(); k++) e.sources.add(s.getString(k));
            JSONArray l = j.optJSONArray("labels");
            if (l != null) for (int k = 0; k < l.length(); k++) e.labels.add(unescapeHtml(l.getString(k)));
            JSONArray h = j.optJSONArray("history");
            if (h != null) for (int k = 0; k < h.length(); k++) e.history.add(ordered(h.getJSONObject(k),
                    "path", "sha256", "size", "lastModified", "replacedOn", "source"));
            entries.put(e.path.toLowerCase(Locale.ROOT), e);
        }
        JSONObject current = old.optJSONObject("current");
        if (current != null) {
            for (String form : current.keySet()) {
                manifestForms.put(form, ordered(current.getJSONObject(form), "versiuneJ", "versiuneP", "validator", "pdf", "history"));
            }
        }
        JSONObject integ = old.optJSONObject("integrator");
        if (integ != null) integrator = ordered(integ, "versiune");
        synced = old.optString("synced", null);
    }

    private static Map<String, Object> ordered(JSONObject j, String... keys) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : keys) if (j.has(k) && !j.isNull(k)) m.put(k, j.get(k));
        for (String k : new TreeSet<>(j.keySet())) if (!m.containsKey(k) && !j.isNull(k)) m.put(k, j.get(k));
        return m;
    }

    // ---------------------------------------------------------------- run

    public String sync() throws Exception {
        synced = now;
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

        // 2. Declaration pages, crawled from the index, and every file they link.
        crawlPages();

        // 3. Everything the manifests and pages list.
        runAll(entries.values().stream().filter(e -> e.wanted)
                .map(e -> (Job) () -> fetch(e.path, null, null, mustRefresh(e), false)).toList());

        // 4. Every numbered folder of each series, current or historical.
        System.out.println("ANAF mirror: probing " + series.size() + " folder series");
        runAll(series.values().stream().map(s -> (Job) () -> probeSeries(s)).toList());

        writeCatalog();
        writeCurrentLists();
        String summary = "ANAF mirror: " + downloaded + " new, " + changed + " changed (old copy kept in lib/history), "
                + unchanged + " unchanged, " + missing + " missing on ANAF; " + entries.size() + " files in lib/catalog.json";
        if (failures.get() > 0) summary += "; " + failures + " downloads failed, run again to retry them";
        return summary;
    }

    public int verify() throws Exception {
        int bad = 0;
        for (Entry e : entries.values()) {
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
            for (Map<String, Object> h : e.history) {
                File hf = new File(lib, (String) h.get("path"));
                if (!hf.exists() || !sha256(hf).equals(h.get("sha256"))) {
                    System.err.println("history copy bad: " + h.get("path"));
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
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("versiuneJ", text(d, "versiuneJ"));
                f.put("versiuneP", text(d, "versiuneP"));
                f.put("validator", pathOf(text(d, "JURL")));
                f.put("pdf", pathOf(text(d, "PURL")));
                f.put("history", pathOf(text(d, "DURL")));
                manifestForms.put(d.getTagName(), f);
            }
        }
        Element integ = first(xml.getDocumentElement(), "integrator");
        if (integ != null) {
            integrator = new LinkedHashMap<>();
            integrator.put("versiune", text(integ, "versiune"));
        }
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
        Deque<String> queue = new ArrayDeque<>(List.of(PAGES_INDEX));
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
                String pageName = page.substring(PAGES_DIR.length());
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
                    if (lower.startsWith(PAGES_DIR.toLowerCase(Locale.ROOT)) && !p.substring(PAGES_DIR.length()).contains("/")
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
            for (Map<String, Object> h : e.history) knownSha.add((String) h.get("sha256"));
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
            Map<String, Object> hist = new LinkedHashMap<>();
            hist.put("path", hpath);
            hist.put("sha256", sha);
            hist.put("size", (long) bytes.length);
            hist.put("replacedOn", c.date);
            hist.put("source", c.source);
            e.history.add(hist);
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
            e.url = ORIGIN + path;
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

        String encoded = Arrays.stream(path.split("/"))
                .map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
        HttpRequest.Builder req = HttpRequest.newBuilder(new URI(ORIGIN + encoded))
                .timeout(Duration.ofMinutes(5))
                .header("User-Agent", "declaratii-anaf mirror");
        if (known != null && known.lastModified != null && target.exists()) req.header("If-Modified-Since", known.lastModified);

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
            if (code == 304) {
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
                    known.lastChecked = now;
                    known.status = target.exists() ? "gone" : "missing";
                    known.httpStatus = code;
                }
                if ("missing".equals(known.status)) missing.incrementAndGet();
                return known;
            }
            if (code != 200) {
                failures.incrementAndGet();
                System.err.println("ANAF mirror: HTTP " + code + " for " + path);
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
                } else {
                    if (target.exists()) {
                        keepHistory(known, target);
                        changed.incrementAndGet();
                    } else {
                        downloaded.incrementAndGet();
                    }
                    target.getParentFile().mkdirs();
                    Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    known.sha256 = sha;
                    known.size = target.length();
                    known.lastChanged = now;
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
        Map<String, Object> hist = new LinkedHashMap<>();
        hist.put("path", hpath);
        hist.put("sha256", sha);
        hist.put("size", h.length());
        if (e.lastModified != null) hist.put("lastModified", e.lastModified);
        hist.put("replacedOn", now);
        hist.put("source", "anaf");
        e.history.add(hist);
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
        for (Job job : jobs) {
            pool.submit(() -> {
                try {
                    job.run();
                } catch (Throwable t) {
                    failures.incrementAndGet();
                    System.err.println("ANAF mirror: " + t);
                }
            });
        }
        pool.shutdown();
        pool.awaitTermination(12, TimeUnit.HOURS);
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
        List<Map<String, Object>> files = entries.values().stream()
                .sorted(Comparator.comparing(e -> e.path.toLowerCase(Locale.ROOT)))
                .map(Entry::toMap).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("about", "Mirror of static.anaf.ro for DUKIntegrator. Each path below is lib/<path> and "
                + "https://static.anaf.ro/<path>; earlier copies ANAF overwrote are listed under history. "
                + "Written by ./gradlew updateFromANAF.");
        out.put("synced", synced != null ? synced : now);
        out.put("integrator", integrator);
        out.put("current", manifestForms);
        out.put("files", files);
        Files.writeString(catalogFile.toPath(), Json.write(out), StandardCharsets.UTF_8);
    }

    /** The lists the API reads: forms in the current update5 manifest and their versions. */
    void writeCurrentLists() throws IOException {
        if (manifestForms.isEmpty()) return;
        StringBuilder versions = new StringBuilder("Declaratie;VersiuneJ;VersiuneP\n");
        StringBuilder packages = new StringBuilder();
        for (Map.Entry<String, Map<String, Object>> f : manifestForms.entrySet()) {
            versions.append(f.getKey()).append(';').append(f.getValue().get("versiuneJ")).append(';')
                    .append(f.getValue().get("versiuneP")).append('\n');
            packages.append(f.getKey().toLowerCase(Locale.ROOT)).append('\n');
        }
        Files.writeString(new File(root, "api/config/versiuniCurente.txt").toPath(), versions, StandardCharsets.UTF_8);
        Files.writeString(new File(root, "api/src/main/resources/packages.txt").toPath(), packages, StandardCharsets.UTF_8);
    }
}
