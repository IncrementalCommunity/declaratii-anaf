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
 * chosen its jars are fetched into lib/, checked, and kept there; the official DUKIntegrator used to download every
 * declaration up front instead.
 *
 * Lines: FORM;versionJ;versionP;validatorPath;validatorSha256;pdfPath;pdfSha256
 */
public final class LazyForms {

    public static final String LIST = "formulare.txt";
    private static final String ORIGIN = "https://static.anaf.ro/";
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
     * The jars of the declaration in libPath, fetched when missing. False (with the reason on stderr) when they
     * are missing and cannot be fetched; the validator then reports the missing file as before.
     */
    public static boolean ensure(String form, String configPath, String libPath) {
        if (form == null || libPath == null) return true;
        Map<String, String[]> m = forms(configPath);
        if (m == null) return true;
        String[] f = m.get(form.toUpperCase());
        if (f == null) return true;
        try {
            fetch(f[3], f[4], new File(libPath, form + "Validator.jar"));
            fetch(f[5], f[6], new File(libPath, form + "Pdf.jar"));
            return true;
        } catch (IOException e) {
            System.err.println("Nu am putut aduce " + form + " de pe static.anaf.ro: " + e.getMessage());
            return false;
        }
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
            Path tmp = Files.createTempFile(dir.toPath(), "fetch", ".part");
            try {
                HttpResponse<Path> r = http.send(HttpRequest.newBuilder(URI.create(ORIGIN + path.replace(" ", "%20")))
                        .timeout(Duration.ofMinutes(2)).header("User-Agent", "declaratii-anaf").build(), HttpResponse.BodyHandlers.ofFile(tmp));
                if (r.statusCode() != 200) throw new IOException("static.anaf.ro a raspuns " + r.statusCode() + " pentru " + path);
                if (!sha256.isEmpty()) {
                    String got = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(tmp)));
                    if (!got.equalsIgnoreCase(sha256)) {
                        throw new IOException("ANAF serveste alt continut decat cel cunoscut pentru " + path + "; descarcati o versiune mai noua a pachetului");
                    }
                }
                Files.move(tmp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("Adus de pe static.anaf.ro: " + path);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("descarcare intrerupta");
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }
}
