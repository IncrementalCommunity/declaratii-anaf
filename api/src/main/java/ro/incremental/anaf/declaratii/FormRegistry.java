package ro.incremental.anaf.declaratii;

import dec.Validation;
import org.json.JSONArray;
import org.json.JSONObject;
import pdf.PdfCreation;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Every version of every form's validator and PDF creator found in the ANAF mirror (lib/catalog.json).
 *
 * ANAF keeps each version of a form in a numbered folder on static.anaf.ro (update5/D300, D300_1 ... D300_27);
 * copies that ANAF overwrote in place are kept under lib/history. Each version is loaded in its own class
 * loader, because every version of a form uses the same Java packages (d300, d300validator). The shared ANAF
 * libraries (dec, pdf, validator, iText, BouncyCastle) come from the application class path.
 */
public final class FormRegistry {

    /** One loadable version of a form. */
    public static final class Version {
        public final String form;
        public final String id;          // the folder name (D300_27) or the history copy (D300@2016-03-18_ab12cd34)
        public final int order;          // folder number; history copies sort before every folder
        public final File validatorJar;
        public final File pdfJar;        // null when no PDF creator was kept for this version
        public final String validatorPath;
        public final String pdfPath;
        public final String lastModified;
        public final String source;      // "anaf" for a numbered folder, else where the copy came from
        public boolean current;

        Version(String form, String id, int order, File validatorJar, File pdfJar, String validatorPath, String pdfPath,
                String lastModified, String source) {
            this.form = form;
            this.id = id;
            this.order = order;
            this.validatorJar = validatorJar;
            this.pdfJar = pdfJar;
            this.validatorPath = validatorPath;
            this.pdfPath = pdfPath;
            this.lastModified = lastModified;
            this.source = source;
        }

        JSONObject toJSON() {
            JSONObject o = new JSONObject();
            o.put("version", id);
            o.put("current", current);
            o.put("source", source);
            if (lastModified != null) o.put("lastModified", lastModified);
            o.put("validator", "/anaf/" + validatorPath);
            if (pdfPath != null) o.put("pdf", "/anaf/" + pdfPath);
            return o;
        }
    }

    /** A version opened in its own class loader. */
    public static final class Loaded implements AutoCloseable {
        public final Version version;
        private final ClassLoader loader;
        private final boolean cached;

        Loaded(Version version, ClassLoader loader, boolean cached) {
            this.version = version;
            this.loader = loader;
            this.cached = cached;
        }

        /** Releases the jars of a version opened with {@link #open}; a version kept by {@link #load} stays open. */
        @Override
        public void close() {
            if (!cached && loader instanceof URLClassLoader) {
                try { ((URLClassLoader) loader).close(); } catch (IOException ignored) { }
            }
        }

        public Validation newValidator() throws ReflectiveOperationException {
            String pkg = version.form.toLowerCase(Locale.ROOT) + "validator";
            return (Validation) Class.forName(pkg + ".Validator", true, loader).getDeclaredConstructor().newInstance();
        }

        /**
         * Whether this version's validator and PDF creator can run on in-memory files: every class that touches files
         * was rewritten to go through memio, the shared ANAF jars are the patched copies, and ANAF_IN_MEMORY is not
         * "false". Otherwise the request uses a private folder on disk.
         */
        public boolean inMemory() {
            return IN_MEMORY && loader instanceof FormClassLoader f && f.unsupported.isEmpty();
        }

        /** File access in this version that the rewrite does not cover (why it is not run in memory). */
        public Set<String> notInMemory() {
            return loader instanceof FormClassLoader f ? f.unsupported : Set.of("not loaded by the form class loader");
        }

        public PdfCreation newPdfCreator() throws ReflectiveOperationException {
            if (version.pdfJar == null) return null;
            String pkg = version.form.toLowerCase(Locale.ROOT);
            return (PdfCreation) Class.forName(pkg + ".PdfCreator", true, loader).getDeclaredConstructor().newInstance();
        }
    }

    private static final Pattern FOLDER_JAR = Pattern.compile(
            "^static/10/Anaf/update5/([A-Za-z0-9]+?)(?:_(\\d+))?/([A-Za-z0-9]+)Validator\\.jar$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HISTORY_ID = Pattern.compile("^(.+?)Validator@(\\d{4}-\\d{2}-\\d{2})_([0-9a-f]{8})\\.jar$");

    private static volatile FormRegistry instance;

    private final File lib;
    private final JSONObject catalog;
    private final Map<String, JSONObject> files = new HashMap<>();             // lower-cased path -> entry
    private final Map<String, List<Version>> forms = new TreeMap<>();
    private final Map<String, Loaded> loaded = new ConcurrentHashMap<>();

    public static FormRegistry get() {
        if (instance == null) {
            synchronized (FormRegistry.class) {
                if (instance == null) instance = new FormRegistry(findMirror());
            }
        }
        return instance;
    }

    /** ANAF_MIRROR, else the first lib/catalog.json found from the working folder upwards. */
    static File findMirror() {
        String env = System.getenv("ANAF_MIRROR");
        if (env != null && !env.isEmpty()) return new File(env).getAbsoluteFile();
        for (File dir = new File("").getAbsoluteFile(); dir != null; dir = dir.getParentFile()) {
            File lib = new File(dir, "lib");
            if (new File(lib, "catalog.json").isFile()) return lib;
        }
        throw new IllegalStateException("No ANAF mirror found: set ANAF_MIRROR to the lib folder that holds catalog.json");
    }

    private FormRegistry(File lib) {
        this.lib = lib;
        try {
            this.catalog = new JSONObject(new String(Files.readAllBytes(new File(lib, "catalog.json").toPath()), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + new File(lib, "catalog.json"), e);
        }
        JSONArray all = catalog.getJSONArray("files");
        for (int i = 0; i < all.length(); i++) {
            JSONObject e = all.getJSONObject(i);
            files.put(e.getString("path").toLowerCase(Locale.ROOT), e);
        }
        for (JSONObject e : files.values()) addVersions(e);
        JSONObject current = catalog.optJSONObject("current");
        for (List<Version> versions : forms.values()) {
            versions.sort(Comparator.comparingInt((Version v) -> v.order).thenComparing(v -> v.id));
            String form = versions.get(0).form;
            JSONObject c = null;
            if (current != null) {
                for (String k : current.keySet()) if (k.equalsIgnoreCase(form)) c = current.getJSONObject(k);
            }
            String currentPath = c == null ? null : c.optString("validator", null);
            for (Version v : versions) {
                if (currentPath != null && v.validatorPath.equalsIgnoreCase(currentPath)) v.current = true;
            }
        }
    }

    private void addVersions(JSONObject e) {
        String path = e.getString("path");
        Matcher m = FOLDER_JAR.matcher(path);
        if (!m.matches() || !m.group(1).equalsIgnoreCase(m.group(3))) return;
        String form = m.group(1).toUpperCase(Locale.ROOT);
        String folder = path.substring(0, path.lastIndexOf('/'));
        String folderName = folder.substring(folder.lastIndexOf('/') + 1);
        int order = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));

        JSONObject pdf = files.get((folder + "/" + m.group(1) + "Pdf.jar").toLowerCase(Locale.ROOT));
        if (!"missing".equals(e.optString("status")) && new File(lib, path).isFile()) {
            String pdfPath = pdf != null && new File(lib, pdf.getString("path")).isFile() ? pdf.getString("path") : null;
            add(new Version(form, folderName, order, new File(lib, path), pdfPath == null ? null : new File(lib, pdfPath),
                    path, pdfPath, e.optString("lastModified", null), "anaf"));
        }

        // Copies ANAF overwrote at this path, and older copies from this repository's own past.
        JSONArray history = e.optJSONArray("history");
        if (history == null) return;
        Map<String, String> pdfByDate = new HashMap<>();
        JSONArray pdfHistory = pdf == null ? null : pdf.optJSONArray("history");
        if (pdfHistory != null) {
            for (int i = 0; i < pdfHistory.length(); i++) {
                String p = pdfHistory.getJSONObject(i).getString("path");
                Matcher d = Pattern.compile("@(\\d{4}-\\d{2}-\\d{2})_").matcher(p);
                if (d.find()) pdfByDate.putIfAbsent(d.group(1), p);
            }
        }
        for (int i = 0; i < history.length(); i++) {
            JSONObject h = history.getJSONObject(i);
            String hpath = h.getString("path");
            String name = hpath.substring(hpath.lastIndexOf('/') + 1);
            Matcher hm = HISTORY_ID.matcher(name);
            if (!hm.matches() || !new File(lib, hpath).isFile()) continue;
            String pdfPath = pdfByDate.get(hm.group(2));
            add(new Version(form, form + "@" + hm.group(2) + "_" + hm.group(3), -1, new File(lib, hpath),
                    pdfPath == null ? null : new File(lib, pdfPath), hpath, pdfPath,
                    h.optString("lastModified", hm.group(2)), h.optString("source", "anaf")));
        }
    }

    private void add(Version v) {
        forms.computeIfAbsent(v.form, k -> new ArrayList<>()).add(v);
    }

    public Set<String> forms() {
        return forms.keySet();
    }

    public List<Version> versions(String form) {
        return forms.getOrDefault(form.toUpperCase(Locale.ROOT), Collections.emptyList());
    }

    /** "latest" (or empty) is the current manifest's version; else a folder name, its number, or a history id. */
    public Version find(String form, String version) {
        List<Version> versions = versions(form);
        if (versions.isEmpty()) return null;
        if (version == null || version.isEmpty() || version.equalsIgnoreCase("latest") || version.equalsIgnoreCase("current")) {
            for (Version v : versions) if (v.current) return v;
            return versions.get(versions.size() - 1);
        }
        for (Version v : versions) {
            if (v.id.equalsIgnoreCase(version) || (v.order >= 0 && version.matches("\\d+") && v.order == Integer.parseInt(version))) {
                return v;
            }
        }
        return null;
    }

    /** Opens a version and keeps it open for later requests. */
    public Loaded load(Version v) {
        return loaded.computeIfAbsent(v.form + "|" + v.id, k -> new Loaded(v, classLoader(v), true));
    }

    /** A version already kept open, or a new class loader that the caller closes (used while trying versions). */
    public Loaded open(Version v) {
        Loaded kept = loaded.get(v.form + "|" + v.id);
        return kept != null ? kept : new Loaded(v, classLoader(v), false);
    }

    private static ClassLoader classLoader(Version v) {
        List<URL> urls = new ArrayList<>();
        List<File> jars = new ArrayList<>();
        try {
            urls.add(v.validatorJar.toURI().toURL());
            jars.add(v.validatorJar);
            if (v.pdfJar != null) {
                urls.add(v.pdfJar.toURI().toURL());
                jars.add(v.pdfJar);
            }
        } catch (MalformedURLException ex) {
            throw new IllegalStateException(ex);
        }
        return new FormClassLoader(urls.toArray(new URL[0]), jars, FormRegistry.class.getClassLoader());
    }

    /** ANAF_IN_MEMORY=false turns the in-memory files off; they also need the patched shared jars on the class path. */
    static final boolean IN_MEMORY = !"false".equalsIgnoreCase(System.getenv("ANAF_IN_MEMORY")) && sharedJarsPatched();

    private static boolean sharedJarsPatched() {
        try (InputStream in = FormRegistry.class.getClassLoader().getResourceAsStream("dec/DECValidatorRoot.class")) {
            return in != null && new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1)
                    .contains("ro/incremental/anaf/memio/");
        } catch (IOException e) {
            return false;
        }
    }

    /** The order versions are tried in when none is given: the current manifest's, then newest to oldest. */
    public List<Version> candidates(String form) {
        List<Version> out = new ArrayList<>(versions(form));
        out.sort(Comparator.comparing((Version v) -> !v.current)
                .thenComparing(Comparator.comparingInt((Version v) -> v.order).reversed())
                .thenComparing(Comparator.comparing((Version v) -> v.id).reversed()));
        return out;
    }

    /** The mirrored file at this path, if the catalog lists it and it is on disk. */
    public File file(String path) {
        if (path == null || path.contains("..")) return null;
        JSONObject e = files.get(path.toLowerCase(Locale.ROOT));
        String real = e != null ? e.getString("path") : null;
        if (real == null) {
            // a copy kept in lib/history
            for (JSONObject f : files.values()) {
                JSONArray h = f.optJSONArray("history");
                if (h == null) continue;
                for (int i = 0; i < h.length(); i++) {
                    if (h.getJSONObject(i).getString("path").equalsIgnoreCase(path)) real = h.getJSONObject(i).getString("path");
                }
            }
        }
        if (real == null) return null;
        File f = new File(lib, real);
        return f.isFile() ? f : null;
    }

    /**
     * What ANAF's declaration pages publish for a form: smart PDFs (soft A), validator zips (soft J), structure and
     * validation documents (Anexa), XSD schemas. Matched by the form's code in the file name (d300_v12.xsd,
     * structura_D300_v12.0.0.pdf, D300_v12.0.2.pdf), newest first.
     */
    public JSONArray documents(String form) {
        String code = form.toLowerCase(Locale.ROOT);
        Pattern p = Pattern.compile("(^|[^a-z0-9])" + Pattern.quote(code) + "([^a-z0-9]|validator|pdf|$)");
        List<JSONObject> found = new ArrayList<>();
        for (JSONObject e : files.values()) {
            String path = e.getString("path");
            if (!path.startsWith("static/10/Anaf/Declaratii_R/") || path.toLowerCase(Locale.ROOT).endsWith(".html")
                    || path.toLowerCase(Locale.ROOT).endsWith(".htm")) continue;
            String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (!p.matcher(name).find() || !new File(lib, path).isFile()) continue;
            JSONObject o = new JSONObject();
            o.put("path", "/anaf/" + path);
            o.put("name", path.substring(path.lastIndexOf('/') + 1));
            o.put("kind", kind(name, e.optJSONArray("labels")));
            if (e.has("labels")) o.put("labels", e.getJSONArray("labels"));
            if (e.has("lastModified")) o.put("lastModified", e.getString("lastModified"));
            if (e.has("size")) o.put("size", e.getLong("size"));
            found.add(o);
        }
        found.sort(Comparator.comparing((JSONObject o) -> parseDate(o.optString("lastModified"))).reversed());
        return new JSONArray(found);
    }

    private static String kind(String name, JSONArray labels) {
        String l = labels == null || labels.length() == 0 ? "" : labels.getString(0).toLowerCase(Locale.ROOT);
        if (name.endsWith(".xsd") || l.startsWith("schema")) return "schema";
        if (name.endsWith(".zip") || l.startsWith("soft j")) return "softJ";
        if (name.startsWith("structura") || l.startsWith("anexa") || l.startsWith("structura")) return "anexa";
        if (l.startsWith("soft a") || name.endsWith(".pdf")) return "softA";
        return "other";
    }

    private static long parseDate(String rfc1123) {
        try {
            return java.time.ZonedDateTime.parse(rfc1123, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond();
        } catch (Exception e) {
            return 0;
        }
    }

    public JSONObject entry(String path) {
        return files.get(path.toLowerCase(Locale.ROOT));
    }

    public JSONObject summary() {
        JSONObject o = new JSONObject();
        o.put("synced", catalog.optString("synced"));
        o.put("files", files.size());
        o.put("forms", forms.size());
        o.put("versions", forms.values().stream().mapToInt(List::size).sum());
        o.put("loaded", loaded.size());
        o.put("mirror", lib.getAbsolutePath());
        return o;
    }

    /**
     * Looks in the version's own jars first, so each version gets its own d300/d300validator classes, but takes
     * the shared ANAF interfaces and libraries from the application, so they match the ones the service uses.
     */
    static final class FormClassLoader extends URLClassLoader {
        private static final String[] SHARED = {
                "java.", "javax.", "jdk.", "sun.", "com.sun.", "dec.", "pdf.", "validator.",
                "com.itextpdf.", "com.lowagie.", "org.bouncycastle.", "org.w3c.", "org.xml.", "org.json.",
                "ro.incremental.anaf.memio."
        };

        /** Classes rewritten so their file access goes through memio, by class name. */
        private final Map<String, byte[]> rewritten = new HashMap<>();
        /** File access the rewrite does not cover; empty when the version can run on in-memory files. */
        final Set<String> unsupported = new TreeSet<>();

        FormClassLoader(URL[] urls, List<File> jars, ClassLoader parent) {
            super(urls, parent);
            if (!IN_MEMORY) return;
            for (File jar : jars) {
                try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(jar)) {
                    for (java.util.zip.ZipEntry e : Collections.list(z.entries())) {
                        if (!e.getName().endsWith(".class")) continue;
                        byte[] bytes;
                        try (InputStream in = z.getInputStream(e)) {
                            bytes = in.readAllBytes();
                        }
                        ro.incremental.anaf.memio.Rewriter.Outcome o = ro.incremental.anaf.memio.Rewriter.rewrite(bytes);
                        unsupported.addAll(o.unsupported());
                        if (o.changed()) {
                            String name = e.getName().substring(0, e.getName().length() - 6).replace('/', '.');
                            rewritten.putIfAbsent(name, o.bytes());
                        }
                    }
                } catch (Exception ex) {
                    unsupported.add(jar.getName() + ": " + ex);
                }
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] b = rewritten.get(name);
            if (b != null) return defineClass(name, b, 0, b.length);
            return super.findClass(name);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            for (String s : SHARED) {
                if (name.startsWith(s)) return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null) {
                    try {
                        c = findClass(name);
                    } catch (ClassNotFoundException ignored) {
                        c = getParent().loadClass(name);
                    }
                }
                if (resolve) resolveClass(c);
                return c;
            }
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            return own != null ? own : super.getResource(name);
        }
    }
}
