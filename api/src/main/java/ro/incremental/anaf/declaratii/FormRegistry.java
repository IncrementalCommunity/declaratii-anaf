package ro.incremental.anaf.declaratii;

import dec.Validation;
import ro.incremental.anaf.mirror.Catalog;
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
 * Every version of every form's validator and PDF creator found in the ANAF mirror (lib/catalog.xml).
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

        JsonObject toJSON() {
            JsonObject o = new JsonObject();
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
    private final Catalog catalog;
    private final Map<String, Catalog.FileEntry> files = new HashMap<>();      // lower-cased path -> entry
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

    /**
     * ANAF_MIRROR, else the first lib/catalog.xml found from the working folder upwards, else (a downloaded package)
     * the catalog shipped in the package's anaf/ folder, used as a lazy mirror in a per-user cache folder.
     */
    static File findMirror() {
        String env = System.getenv("ANAF_MIRROR");
        if (env != null && !env.isEmpty()) return new File(env).getAbsoluteFile();
        for (File dir = new File("").getAbsoluteFile(); dir != null; dir = dir.getParentFile()) {
            File lib = new File(dir, "lib");
            if (new File(lib, Catalog.FILE_NAME).isFile()) return lib;
        }
        File packaged = packagedCatalog();
        if (packaged != null) return lazyCache(packaged);
        throw new IllegalStateException("No ANAF mirror found: set ANAF_MIRROR to the lib folder that holds catalog.xml");
    }

    /** The folder above lib/ that holds this class's jar: an installation or a downloaded package. */
    static File packageHome() {
        try {
            File jar = new File(FormRegistry.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.isFile() && jar.getParentFile() != null ? jar.getParentFile().getParentFile() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** <package>/anaf/catalog.xml, shipped in a downloaded package (or beside the jars, in the desktop application). */
    private static File packagedCatalog() {
        File home = packageHome();
        if (home == null) return null;
        for (File dir : new File[]{home, jarFolder()}) {
            File catalog = dir == null ? null : new File(dir, "anaf/" + Catalog.FILE_NAME);
            if (catalog != null && catalog.isFile()) return catalog;
        }
        return null;
    }

    /** The folder that holds this class's jar. */
    static File jarFolder() {
        try {
            File jar = new File(FormRegistry.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return jar.isFile() ? jar.getParentFile() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The per-user cache that holds what was fetched from static.anaf.ro, with the package's catalog copied in
     * (replaced when the package brings a newer one): ANAF_CACHE, else %LOCALAPPDATA%\declaratii-anaf on Windows,
     * ~/Library/Caches/declaratii-anaf on macOS, $XDG_CACHE_HOME (or ~/.cache)/declaratii-anaf elsewhere.
     */
    private static File lazyCache(File packaged) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home");
        File dir;
        if (System.getenv("ANAF_CACHE") != null && !System.getenv("ANAF_CACHE").isEmpty()) dir = new File(System.getenv("ANAF_CACHE"));
        else if (os.contains("win") && System.getenv("LOCALAPPDATA") != null) dir = new File(System.getenv("LOCALAPPDATA"), "declaratii-anaf");
        else if (os.contains("mac")) dir = new File(home, "Library/Caches/declaratii-anaf");
        else if (System.getenv("XDG_CACHE_HOME") != null && !System.getenv("XDG_CACHE_HOME").isEmpty()) dir = new File(System.getenv("XDG_CACHE_HOME"), "declaratii-anaf");
        else dir = new File(home, ".cache/declaratii-anaf");
        File catalog = new File(dir, Catalog.FILE_NAME);
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Nu pot crea " + dir);
            if (!catalog.isFile() || catalog.lastModified() < packaged.lastModified()) {
                java.nio.file.Files.copy(packaged.toPath(), catalog.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Nu pot pregati cache-ul " + dir + ": " + e.getMessage(), e);
        }
        System.out.println("declaratii-anaf: lazy mirror in " + dir);
        return dir.getAbsoluteFile();
    }

    private FormRegistry(File lib) {
        this.lib = lib;
        try {
            this.catalog = Catalog.read(new File(lib, Catalog.FILE_NAME));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + new File(lib, Catalog.FILE_NAME), e);
        }
        for (Catalog.FileEntry e : catalog.files) files.put(e.path.toLowerCase(Locale.ROOT), e);
        for (Catalog.FileEntry e : catalog.files) addVersions(e);
        for (List<Version> versions : forms.values()) {
            versions.sort(Comparator.comparingInt((Version v) -> v.order).thenComparing(v -> v.id));
            String form = versions.get(0).form;
            String currentPath = null;
            for (Catalog.CurrentForm c : catalog.current.values()) {
                if (c.name().equalsIgnoreCase(form)) currentPath = c.validator();
            }
            for (Version v : versions) {
                if (currentPath != null && v.validatorPath.equalsIgnoreCase(currentPath)) v.current = true;
            }
        }
    }

    private void addVersions(Catalog.FileEntry e) {
        String path = e.path;
        Matcher m = FOLDER_JAR.matcher(path);
        if (!m.matches() || !m.group(1).equalsIgnoreCase(m.group(3))) return;
        String form = m.group(1).toUpperCase(Locale.ROOT);
        String folder = path.substring(0, path.lastIndexOf('/'));
        String folderName = folder.substring(folder.lastIndexOf('/') + 1);
        int order = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));

        Catalog.FileEntry pdf = files.get((folder + "/" + m.group(1) + "Pdf.jar").toLowerCase(Locale.ROOT));
        if (available(e)) {
            String pdfPath = pdf != null && available(pdf) ? pdf.path : null;
            add(new Version(form, folderName, order, new File(lib, path), pdfPath == null ? null : new File(lib, pdfPath),
                    path, pdfPath, e.lastModified, "anaf"));
        }

        // Copies ANAF overwrote at this path, and older copies from this repository's own past.
        Map<String, String> pdfByDate = new HashMap<>();
        if (pdf != null) {
            for (Catalog.Copy c : pdf.copies) {
                Matcher d = Pattern.compile("@(\\d{4}-\\d{2}-\\d{2})_").matcher(c.path());
                if (d.find()) pdfByDate.putIfAbsent(d.group(1), c.path());
            }
        }
        for (Catalog.Copy h : e.copies) {
            String hpath = h.path();
            String name = hpath.substring(hpath.lastIndexOf('/') + 1);
            Matcher hm = HISTORY_ID.matcher(name);
            if (!hm.matches() || !new File(lib, hpath).isFile()) continue;
            String pdfPath = pdfByDate.get(hm.group(2));
            add(new Version(form, form + "@" + hm.group(2) + "_" + hm.group(3), -1, new File(lib, hpath),
                    pdfPath == null ? null : new File(lib, pdfPath), hpath, pdfPath,
                    h.lastModified() != null ? h.lastModified() : hm.group(2), h.source() != null ? h.source() : "anaf"));
        }
    }

    private void add(Version v) {
        forms.computeIfAbsent(v.form, k -> new ArrayList<>()).add(v);
    }

    public Set<String> forms() {
        return forms.keySet();
    }

    /**
     * Forms ANAF publishes only as a smart PDF, with no Java validator (so not in forms()): code -> the newest smart PDF.
     * The code comes from the PDF's name (Z017_v1.0.1_21022023.pdf, D060_XML_0126_090726.pdf, Sinatra_S007_...pdf,
     * formulare/C001.pdf), in the declarations' folders. Checked on 2026-12-07 against every mirrored PDF: each of
     * these is an XFA form, and all but S007 and CP807 build their declaration XML in their own script.
     */
    public Map<String, String> pdfOnlyForms() {
        Pattern name = Pattern.compile("(?:Sinatra_)?([A-Z]{1,3}\\d{1,4})(?:[_-].*)?\\.pdf");
        Map<String, String> out = new TreeMap<>();
        Map<String, Long> when = new HashMap<>();
        for (Catalog.FileEntry e : files.values()) {
            boolean declarations = e.path.startsWith("static/10/Anaf/Declaratii_R/");
            boolean formulare = e.path.startsWith("static/10/Anaf/formulare/") && !e.path.contains("OPANAF");
            if (!declarations && !formulare) continue;
            String file = e.path.substring(e.path.lastIndexOf('/') + 1);
            Matcher m = name.matcher(file);
            if (!m.matches() || formulare && !file.matches("[A-Z]{1,3}\\d{1,4}(_XML)?\\.pdf")) continue;
            String code = m.group(1);
            if (forms.containsKey(code) || file.toLowerCase(Locale.ROOT).contains("anexa")) continue;
            long t = parseDate(e.lastModified);
            if (!out.containsKey(code) || t > when.get(code)) {
                out.put(code, e.path);
                when.put(code, t);
            }
        }
        return out;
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
        return loaded.computeIfAbsent(v.form + "|" + v.id, k -> new Loaded(v, classLoader(fetched(v)), true));
    }

    /** A version already kept open, or a new class loader that the caller closes (used while trying versions). */
    public Loaded open(Version v) {
        Loaded kept = loaded.get(v.form + "|" + v.id);
        return kept != null ? kept : new Loaded(v, classLoader(fetched(v)), false);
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

    /**
     * ANAF_IN_MEMORY=false turns the in-memory files off; they also need the patched shared jars on the class path,
     * which a build with -PanafMemio=false leaves out.
     */
    static final boolean IN_MEMORY = !"false".equalsIgnoreCase(System.getenv("ANAF_IN_MEMORY")) && sharedJarsPatched();

    private static boolean sharedJarsPatched() {
        try (InputStream in = FormRegistry.class.getClassLoader().getResourceAsStream("dec/DECValidatorRoot.class")) {
            return in != null && new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1)
                    .contains("ro/incremental/anaf/memio/");
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * On disk, or fetchable: the catalog says ANAF serves it (status ok) and fetching is not turned off. With a lazy
     * mirror (catalog.xml alone) every version is listed, and its jars come from static.anaf.ro on first use.
     */
    private boolean available(Catalog.FileEntry e) {
        // ANAF serves "ok" files; the GitHub copy also has those ANAF has removed ("gone"), by their sha256
        return new File(lib, e.path).isFile() || ("ok".equals(e.status) || "gone".equals(e.status))
                && Fetcher.canFetch(e.sha256, "ok".equals(e.status));
    }

    /** The version, with its jars fetched into the mirror folder if they were not there yet. */
    private Version fetched(Version v) {
        for (String path : new String[]{v.validatorPath, v.pdfPath}) {
            if (path == null || new File(lib, path).isFile()) continue;
            Catalog.FileEntry e = files.get(path.toLowerCase(Locale.ROOT));
            try {
                Fetcher.ensure(lib, path, e == null ? null : e.sha256);
            } catch (IOException ex) {
                throw new IllegalStateException(ex.getMessage(), ex);
            }
        }
        return v;
    }

    /** The catalog (lib/catalog.xml) the registry was built from. */
    Catalog catalog() {
        return catalog;
    }

    /** How many of the catalog's files are in the mirror folder now (the rest are fetched when needed). */
    long localFiles() {
        return files.values().stream().filter(f -> new File(lib, f.path).isFile()).count();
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
        Catalog.FileEntry e = files.get(path.toLowerCase(Locale.ROOT));
        String real = e != null ? e.path : null;
        String copySha = null;
        if (real == null) {
            // a copy kept in lib/history
            for (Catalog.FileEntry f : files.values()) {
                for (Catalog.Copy c : f.copies) if (c.path().equalsIgnoreCase(path)) { real = c.path(); copySha = c.sha256(); }
            }
        }
        if (real == null) return null;
        File f = new File(lib, real);
        if (f.isFile()) return f;
        if (copySha != null) {
            // ANAF no longer has it; the GitHub copy does, by its sha256
            if (!Fetcher.canFetch(copySha, false)) return null;
            try {
                return Fetcher.ensure(lib, real, copySha);
            } catch (IOException ex) {
                System.err.println("declaratii-anaf: " + ex.getMessage());
                return null;
            }
        }
        if (e == null || !available(e)) return null;
        try {
            return Fetcher.ensure(lib, e.path, e.sha256);
        } catch (IOException ex) {
            System.err.println("declaratii-anaf: " + ex.getMessage());
            return null;
        }
    }

    /**
     * What ANAF's declaration pages publish for a form: smart PDFs (soft A), validator zips (soft J), structure and
     * validation documents (Anexa), XSD schemas. Matched by the form's code in the file name (d300_v12.xsd,
     * structura_D300_v12.0.0.pdf, D300_v12.0.2.pdf), newest first.
     */
    public JsonArray documents(String form) {
        String code = form.toLowerCase(Locale.ROOT);
        Pattern p = Pattern.compile("(^|[^a-z0-9])" + Pattern.quote(code) + "([^a-z0-9]|validator|pdf|$)");
        List<JsonObject> found = new ArrayList<>();
        for (Catalog.FileEntry e : files.values()) {
            String path = e.path;
            if (!(path.startsWith("static/10/Anaf/Declaratii_R/") || path.startsWith("static/10/Anaf/formulare/")) || path.toLowerCase(Locale.ROOT).endsWith(".html")
                    || path.toLowerCase(Locale.ROOT).endsWith(".htm")) continue;
            String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
            if (!p.matcher(name).find() || !available(e)) continue;
            JsonObject o = new JsonObject();
            o.put("path", "/anaf/" + path);
            o.put("name", path.substring(path.lastIndexOf('/') + 1));
            o.put("kind", kind(name, e.labels));
            if (!e.labels.isEmpty()) o.put("labels", new JsonArray(e.labels));
            if (e.lastModified != null) o.put("lastModified", e.lastModified);
            if (e.size != null) o.put("size", e.size);
            found.add(o);
        }
        found.sort(Comparator.comparing((JsonObject o) -> parseDate(o.optString("lastModified"))).reversed());
        return new JsonArray(found);
    }

    private static String kind(String name, Collection<String> labels) {
        String l = labels == null || labels.isEmpty() ? "" : labels.iterator().next().toLowerCase(Locale.ROOT);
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

    public Catalog.FileEntry entry(String path) {
        return files.get(path.toLowerCase(Locale.ROOT));
    }

    public JsonObject summary() {
        JsonObject o = new JsonObject();
        o.put("synced", catalog.synced);
        o.put("files", files.size());
        o.put("filesLocal", localFiles());
        o.put("fetchMissing", !Fetcher.OFFLINE);
        o.put("sources", String.join(",", Fetcher.SOURCES));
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
                "com.itextpdf.", "com.lowagie.", "org.bouncycastle.", "org.w3c.", "org.xml.",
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
