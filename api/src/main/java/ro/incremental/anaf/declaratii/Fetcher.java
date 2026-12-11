/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Lazy mirror: a file the catalog lists but the mirror folder does not hold yet is fetched the first time it is
 * needed (a declaration that needs that version, /anaf/... or /mirror/...), checked against the catalog's sha256 and
 * kept in the mirror folder for next time. So the service can start with lib/catalog.xml alone.
 *
 * Sources, tried in the order of ANAF_SOURCES (default "ghcr,anaf"):
 *   ghcr  the repository's copy on GitHub: every mirrored file is a blob of ghcr.io/incrementalcommunity/
 *         declaratii-anaf-files (ANAF_GHCR_REPO), pushed with oras; a blob's address is its sha256, so the catalog
 *         says where each file is. Also holds files ANAF has since removed.
 *   anaf  static.anaf.ro itself, at the file's own address.
 *
 * ANAF_OFFLINE=true turns fetching off: then only the files already in the mirror folder are used.
 */
final class Fetcher {

    static final boolean OFFLINE = "true".equalsIgnoreCase(System.getenv("ANAF_OFFLINE"));
    static final List<String> SOURCES = sources();
    static final String GHCR_REPO = env("ANAF_GHCR_REPO", "incrementalcommunity/declaratii-anaf-files");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    // the registry answers a blob with a redirect to its storage, which must not get the registry's token
    private static final HttpClient REGISTRY = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(20))
            .build();
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();
    private static final Pattern TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
    private static volatile String ghcrToken;
    private static volatile long ghcrTokenUntil;

    private Fetcher() {
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    private static List<String> sources() {
        List<String> out = new ArrayList<>();
        for (String s : env("ANAF_SOURCES", "ghcr,anaf").toLowerCase(Locale.ROOT).split("[,\\s]+")) {
            if ((s.equals("ghcr") || s.equals("anaf")) && !out.contains(s)) out.add(s);
        }
        return out.isEmpty() ? List.of("anaf") : List.copyOf(out);
    }

    /** Whether a file with this sha256 could be fetched (the GitHub copy needs the sha256; ANAF only the path). */
    static boolean canFetch(String sha256, boolean anafServesIt) {
        if (OFFLINE) return false;
        for (String s : SOURCES) {
            if (s.equals("ghcr") && sha256 != null) return true;
            if (s.equals("anaf") && anafServesIt) return true;
        }
        return false;
    }

    /**
     * The mirrored file at lib/path, fetching it first when missing. sha256 is what the catalog recorded (null: not
     * checked, and only static.anaf.ro can be asked). Throws when the file is missing and no source has it.
     */
    static File ensure(File lib, String path, String sha256) throws IOException {
        File target = new File(lib, path);
        if (target.isFile()) return target;
        if (OFFLINE) throw new IOException("Fisierul nu este in mirror si ANAF_OFFLINE=true: " + path);
        synchronized (LOCKS.computeIfAbsent(path.toLowerCase(Locale.ROOT), k -> new Object())) {
            if (target.isFile()) return target;
            File parent = target.getParentFile();
            if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Nu pot crea " + parent);
            List<String> failures = new ArrayList<>();
            for (String source : SOURCES) {
                if (source.equals("ghcr") && sha256 == null) continue;
                Path tmp = Files.createTempFile(parent.toPath(), "fetch", ".part");
                try {
                    if (source.equals("ghcr")) fromGhcr(sha256, tmp);
                    else fromAnaf(path, tmp);
                    if (sha256 != null) {
                        String got = sha256(tmp);
                        if (!got.equalsIgnoreCase(sha256)) {
                            throw new IOException("alt continut decat cel din catalog (rulati ./gradlew updateFromANAF)");
                        }
                    }
                    Files.move(tmp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    try {
                        Files.setPosixFilePermissions(target.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
                    } catch (UnsupportedOperationException ignored) {
                        // not a POSIX file system
                    }
                    System.out.println("declaratii-anaf: adus din " + (source.equals("ghcr") ? "ghcr.io/" + GHCR_REPO : "static.anaf.ro") + " " + path);
                    return target;
                } catch (IOException e) {
                    failures.add((source.equals("ghcr") ? "ghcr.io" : "static.anaf.ro") + ": " + e.getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Descarcarea a fost intrerupta: " + path);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }
            throw new IOException("Nu am putut aduce " + path + " (" + String.join("; ", failures) + ")");
        }
    }

    private static void fromAnaf(String path, Path tmp) throws IOException, InterruptedException {
        String encoded = Arrays.stream(path.split("/"))
                .map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
        HttpResponse<Path> resp = HTTP.send(HttpRequest.newBuilder(URI.create(Catalog.ORIGIN + encoded))
                .timeout(Duration.ofMinutes(2)).header("User-Agent", "declaratii-anaf").build(), HttpResponse.BodyHandlers.ofFile(tmp));
        if (resp.statusCode() != 200) throw new IOException("a raspuns " + resp.statusCode());
    }

    /** The blob sha256:<sha256> of the files repository on ghcr.io, with an anonymous pull token. */
    private static void fromGhcr(String sha256, Path tmp) throws IOException, InterruptedException {
        URI blob = URI.create("https://ghcr.io/v2/" + GHCR_REPO + "/blobs/sha256:" + sha256.toLowerCase(Locale.ROOT));
        HttpResponse<Path> resp = REGISTRY.send(HttpRequest.newBuilder(blob).timeout(Duration.ofMinutes(2))
                .header("Authorization", "Bearer " + ghcrToken()).header("User-Agent", "declaratii-anaf").build(),
                HttpResponse.BodyHandlers.ofFile(tmp));
        if (resp.statusCode() / 100 == 3) {
            String location = resp.headers().firstValue("Location").orElseThrow(() -> new IOException("redirect fara Location"));
            resp = HTTP.send(HttpRequest.newBuilder(blob.resolve(location)).timeout(Duration.ofMinutes(2))
                    .header("User-Agent", "declaratii-anaf").build(), HttpResponse.BodyHandlers.ofFile(tmp));
        }
        if (resp.statusCode() != 200) throw new IOException("a raspuns " + resp.statusCode());
    }

    private static String ghcrToken() throws IOException, InterruptedException {
        if (ghcrToken != null && System.currentTimeMillis() < ghcrTokenUntil) return ghcrToken;
        HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(
                        URI.create("https://ghcr.io/token?scope=repository:" + GHCR_REPO + ":pull"))
                .timeout(Duration.ofSeconds(30)).header("User-Agent", "declaratii-anaf").build(), HttpResponse.BodyHandlers.ofString());
        Matcher m = TOKEN.matcher(r.body());
        if (r.statusCode() != 200 || !m.find()) throw new IOException("token ghcr.io: " + r.statusCode());
        ghcrToken = m.group(1);
        ghcrTokenUntil = System.currentTimeMillis() + 4 * 60_000;   // anonymous tokens last about 5 minutes
        return ghcrToken;
    }

    private static String sha256(Path p) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
