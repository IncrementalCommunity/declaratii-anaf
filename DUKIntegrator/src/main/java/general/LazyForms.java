package general;

import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lazy forms: the package does not carry the validators and PDF creators of the declarations. config/formulare.txt
 * (written at build time from ANAF's current manifest and the mirror's catalog) lists, for each declaration, its
 * current versions and where its two jars are on static.anaf.ro, with their sha256. The first time a declaration is
 * chosen its jars are fetched (from the repository's copy on ghcr.io, else from static.anaf.ro), checked, and kept
 * in the download cache the service shares; the official DUKIntegrator used to download every
 * declaration up front instead.
 *
 * Lines: FORM;versionJ;versionP;validatorPath;validatorSha256;pdfPath;pdfSha256
 */
public final class LazyForms {

    public static final String LIST = "formulare.txt";
    private static final String ORIGIN = "https://static.anaf.ro/";
    /** Where to fetch from, in order (ANAF_SOURCES, default "ghcr,anaf"): the GitHub copy by sha256, then ANAF. */
    private static final java.util.List<String> SOURCES = java.util.Arrays.stream(
                    (System.getenv("ANAF_SOURCES") == null ? "ghcr,anaf" : System.getenv("ANAF_SOURCES")).toLowerCase().split("[,\\s]+"))
            .filter(x -> x.equals("ghcr") || x.equals("anaf")).distinct().toList();
    private static final String GHCR_REPO = System.getenv("ANAF_GHCR_REPO") == null
            ? "incrementalcommunity/declaratii-anaf-files" : System.getenv("ANAF_GHCR_REPO");
    private static Map<String, String[]> forms;
    private static HttpClient http;

    private LazyForms() {
    }

    /** The forms list of this installation, or null when it has none (a GUI with all the jars bundled). */
    private static synchronized Map<String, String[]> forms(String configPath) {
        if (forms != null) return forms;
        if (configPath == null) return null;
        File list = new File(configPath, LIST);
        if (!list.isFile()) return null;
        Map<String, String[]> m = new LinkedHashMap<>();
        try {
            for (String line : Files.readAllLines(list.toPath(), StandardCharsets.UTF_8)) {
                String[] f = line.split(";", -1);
                if (f.length >= 7 && !line.startsWith("#")) m.put(f[0].toUpperCase(), f);
            }
        } catch (IOException e) {
            return null;
        }
        forms = m;
        return m;
    }

    public static boolean active(String configPath) {
        return forms(configPath) != null;
    }

    /** versiuniCurente.txt from the list, without loading (and so without fetching) every validator. */
    public static int writeVersionFile(String configPath, String version, String newLine) {
        Map<String, String[]> m = forms(configPath);
        if (m == null) return -1;
        try (BufferedWriter w = Files.newBufferedWriter(new File(configPath, Main._CURRENT_VERSIONS).toPath(), StandardCharsets.UTF_8)) {
            w.write(version);
            for (String[] f : m.values()) {
                w.write(newLine);
                w.write(f[0] + ";" + f[1] + ";" + f[2]);
            }
            w.write(newLine);
            return 0;
        } catch (IOException e) {
            return -1;
        }
    }

    /**
     * The declaration's jars, ready for ANAF's Validator and PdfSuperCreator. Jars already in libPath (bundled with
     * the application) are used from there. Otherwise they are fetched into the shared download cache, laid out like
     * static.anaf.ro (the same folder the service's lazy mirror uses, so neither downloads what the other has), and
     * ANAF's classes are pointed at the version's folder there. False (reason on stderr) when they cannot be fetched.
     */
    public static boolean ensure(String form, String configPath, String libPath) {
        if (form == null) return true;
        if (libPath != null && new File(libPath, form + "Validator.jar").isFile()) return true;
        Map<String, String[]> m = forms(configPath);
        if (m == null) return true;
        String[] f = m.get(form.toUpperCase());
        if (f == null) return true;
        try {
            File cache = cacheDir();
            File validator = new File(cache, f[3]);
            fetch(f[3], f[4], validator);
            if (!f[5].isEmpty()) fetch(f[5], f[6], new File(cache, f[5]));
            String folder = validator.getParentFile().getAbsolutePath() + File.separator;
            UserData.set("validator.Validator", "_libPath", folder);
            UserData.set("validator.Validator", "_rootPath", folder);
            UserData.set("pdf.PdfSuperCreator", "_libPath", folder);
            return true;
        } catch (IOException e) {
            System.err.println("Nu am putut aduce " + form + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * The download cache shared with the service (FormRegistry's lazy mirror): ANAF_MIRROR (a mirror folder, full or
     * lazy), else ANAF_CACHE, else %LOCALAPPDATA%\declaratii-anaf (Windows), ~/Library/Caches/declaratii-anaf (macOS),
     * $XDG_CACHE_HOME or ~/.cache/declaratii-anaf (Linux).
     */
    static File cacheDir() {
        for (String env : new String[]{"ANAF_MIRROR", "ANAF_CACHE"}) {
            String v = System.getenv(env);
            if (v != null && !v.isBlank()) return new File(v.trim());
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        String home = System.getProperty("user.home");
        if (os.contains("win") && System.getenv("LOCALAPPDATA") != null) return new File(System.getenv("LOCALAPPDATA"), "declaratii-anaf");
        if (os.contains("mac")) return new File(home, "Library/Caches/declaratii-anaf");
        String xdg = System.getenv("XDG_CACHE_HOME");
        return new File(xdg != null && !xdg.isBlank() ? xdg : home + "/.cache", "declaratii-anaf");
    }

    private static void fromAnaf(String path, Path tmp) throws IOException, InterruptedException {
        HttpResponse<Path> r = http.send(HttpRequest.newBuilder(URI.create(ORIGIN + path.replace(" ", "%20")))
                .timeout(Duration.ofMinutes(2)).header("User-Agent", "declaratii-anaf").build(), HttpResponse.BodyHandlers.ofFile(tmp));
        if (r.statusCode() != 200) throw new IOException("a raspuns " + r.statusCode());
    }

    /** The blob sha256:<sha256> of the repository's copy on GitHub (pushed with oras by the weekly mirror run). */
    private static void fromGhcr(String sha256, Path tmp) throws IOException, InterruptedException {
        HttpResponse<String> t = http.send(HttpRequest.newBuilder(URI.create("https://ghcr.io/token?scope=repository:" + GHCR_REPO + ":pull"))
                .timeout(Duration.ofSeconds(30)).build(), HttpResponse.BodyHandlers.ofString());
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"").matcher(t.body());
        if (t.statusCode() != 200 || !m.find()) throw new IOException("token " + t.statusCode());
        URI blob = URI.create("https://ghcr.io/v2/" + GHCR_REPO + "/blobs/sha256:" + sha256.toLowerCase());
        HttpClient noRedirect = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(20)).build();
        HttpResponse<Path> r = noRedirect.send(HttpRequest.newBuilder(blob).timeout(Duration.ofMinutes(2))
                .header("Authorization", "Bearer " + m.group(1)).build(), HttpResponse.BodyHandlers.ofFile(tmp));
        if (r.statusCode() / 100 == 3) {
            // the storage the registry redirects to must not get the registry's token
            URI location = blob.resolve(r.headers().firstValue("Location").orElseThrow(() -> new IOException("redirect fara Location")));
            r = http.send(HttpRequest.newBuilder(location).timeout(Duration.ofMinutes(2)).build(), HttpResponse.BodyHandlers.ofFile(tmp));
        }
        if (r.statusCode() != 200) throw new IOException("a raspuns " + r.statusCode());
    }

    private static void fetch(String path, String sha256, File target) throws IOException {
        if (path.isEmpty() || target.isFile()) return;
        synchronized (LazyForms.class) {
            if (target.isFile()) return;
            if (http == null) {
                http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
            }
            File dir = target.getAbsoluteFile().getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Nu pot crea " + dir);
            StringBuilder failures = new StringBuilder();
            for (String source : SOURCES) {
                if (source.equals("ghcr") && sha256.isEmpty()) continue;
                Path tmp = Files.createTempFile(dir.toPath(), "fetch", ".part");
                try {
                    if (source.equals("ghcr")) fromGhcr(sha256, tmp);
                    else fromAnaf(path, tmp);
                    if (!sha256.isEmpty()) {
                        String got = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(tmp)));
                        if (!got.equalsIgnoreCase(sha256)) throw new IOException("alt continut decat cel cunoscut; descarcati o versiune mai noua a pachetului");
                    }
                    Files.move(tmp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    System.out.println("Adus din " + (source.equals("ghcr") ? "ghcr.io/" + GHCR_REPO : "static.anaf.ro") + ": " + path);
                    return;
                } catch (IOException e) {
                    failures.append(failures.length() == 0 ? "" : "; ").append(source.equals("ghcr") ? "ghcr.io" : "static.anaf.ro").append(": ").append(e.getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("descarcare intrerupta");
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new IllegalStateException(e);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            throw new IOException(path + " (" + failures + ")");
        }
    }
}
