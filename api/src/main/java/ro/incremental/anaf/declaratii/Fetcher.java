package ro.incremental.anaf.declaratii;

import ro.incremental.anaf.mirror.Catalog;

import java.io.File;
import java.io.IOException;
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
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Lazy mirror: a file the catalog lists but the mirror folder does not hold yet is fetched from static.anaf.ro the
 * first time it is needed (a declaration that needs that version, or /anaf/...), checked against the catalog's sha256
 * and kept in the mirror folder for next time. So the service can start with lib/catalog.xml alone.
 *
 * ANAF_OFFLINE=true turns fetching off: then only the files already in the mirror folder are used.
 */
final class Fetcher {

    static final boolean OFFLINE = "true".equalsIgnoreCase(System.getenv("ANAF_OFFLINE"));

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private Fetcher() {
    }

    /**
     * The mirrored file at lib/path, fetching it first when missing. sha256 is what the catalog recorded (null: not
     * checked). Throws when the file is missing and cannot be fetched, or when ANAF now serves different bytes.
     */
    static File ensure(File lib, String path, String sha256) throws IOException {
        File target = new File(lib, path);
        if (target.isFile()) return target;
        if (OFFLINE) throw new IOException("Fisierul nu este in oglinda si ANAF_OFFLINE=true: " + path);
        synchronized (LOCKS.computeIfAbsent(path.toLowerCase(), k -> new Object())) {
            if (target.isFile()) return target;
            String encoded = Arrays.stream(path.split("/"))
                    .map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"))
                    .collect(Collectors.joining("/"));
            File parent = target.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Nu pot crea " + parent);
            Path tmp = Files.createTempFile(parent.toPath(), "fetch", ".part");
            try {
                HttpResponse<Path> resp;
                try {
                    resp = HTTP.send(HttpRequest.newBuilder(URI.create(Catalog.ORIGIN + encoded))
                            .timeout(Duration.ofMinutes(2)).header("User-Agent", "declaratii-anaf").build(),
                            HttpResponse.BodyHandlers.ofFile(tmp));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Descarcarea a fost intrerupta: " + path);
                }
                if (resp.statusCode() != 200) {
                    throw new IOException("static.anaf.ro a raspuns " + resp.statusCode() + " pentru " + path);
                }
                if (sha256 != null) {
                    String got = sha256(tmp);
                    if (!got.equalsIgnoreCase(sha256)) {
                        throw new IOException("ANAF serveste acum alt continut decat cel din catalog pentru " + path
                                + " (rulati ./gradlew updateFromANAF)");
                    }
                }
                Files.move(tmp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.setPosixFilePermissions(target.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
                } catch (UnsupportedOperationException ignored) {
                    // not a POSIX file system
                }
                System.out.println("declaratii-anaf: adus din static.anaf.ro " + path);
                return target;
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static String sha256(Path p) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
