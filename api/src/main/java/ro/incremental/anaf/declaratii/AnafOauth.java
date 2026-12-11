/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Properties;

/**
 * ANAF's OAuth authorisation, held here so that e-invoice calls work with no card in the computer
 * (ANAF: "Procedura de inregistrare a aplicatiilor in portalul ANAF si utilizare OAuth", read on 2026-12-09):
 *   authorize  https://logincert.anaf.ro/anaf-oauth2/v1/authorize   in the person's browser, with the certificate
 *   token      https://logincert.anaf.ro/anaf-oauth2/v1/token       Basic client id and secret; token_content_type=jwt
 * The access token lasts 90 days and the refresh token 365; a refresh gives both anew.
 *
 * Two files in the user's easyforme.ro folder:
 *   anaf-oauth        written by the person, from the application they registered with ANAF:
 *                     client_id=..., client_secret=..., redirect_uri=...
 *   anaf-oauth-token  written here (owner-only): the tokens and when they end
 * Neither a secret nor a token is ever logged or given out by the service.
 */
final class AnafOauth {
    static final String AUTHORIZE = System.getenv().getOrDefault("ANAF_OAUTH_AUTHORIZE_URL", "https://logincert.anaf.ro/anaf-oauth2/v1/authorize");
    static final String TOKEN = System.getenv().getOrDefault("ANAF_OAUTH_TOKEN_URL", "https://logincert.anaf.ro/anaf-oauth2/v1/token");
    private static final long ACCESS_DAYS = 90, REFRESH_DAYS = 365, RENEW_BEFORE_DAYS = 10;

    private static volatile String state;

    private AnafOauth() {
    }

    private static File configFile() {
        return new File(ro.incremental.anaf.common.AppDirs.dir(), "anaf-oauth");
    }

    private static File tokenFile() {
        return new File(ro.incremental.anaf.common.AppDirs.dir(), "anaf-oauth-token");
    }

    private static Properties read(File f) {
        Properties p = new Properties();
        if (!f.isFile()) return p;
        try (Reader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            p.load(in);
        } catch (IOException e) {
            // read as empty
        }
        return p;
    }

    private static Properties config() {
        Properties p = read(configFile());
        return p.getProperty("client_id", "").isBlank() || p.getProperty("client_secret", "").isBlank() || p.getProperty("redirect_uri", "").isBlank() ? null : p;
    }

    /** What the person and the callers may know: whether it is set up and until when it holds. No token, no secret. */
    static JsonObject describe() {
        JsonObject o = new JsonObject();
        Properties t = read(tokenFile());
        o.put("configured", config() != null);
        o.put("configFile", configFile().getPath());
        boolean has = !t.getProperty("access_token", "").isBlank();
        o.put("authorised", has && Instant.now().isBefore(instant(t, "refresh_expires_at")));
        if (has) {
            o.put("accessExpiresAt", t.getProperty("access_expires_at"));
            o.put("refreshExpiresAt", t.getProperty("refresh_expires_at"));
        }
        return o;
    }

    private static Instant instant(Properties t, String key) {
        try {
            return Instant.parse(t.getProperty(key, ""));
        } catch (Exception e) {
            return Instant.EPOCH;
        }
    }

    /** The address the person opens in the browser to authorise, with the certificate; null when anaf-oauth is missing. */
    static String authorizeUrl() {
        Properties c = config();
        if (c == null) return null;
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        state = HexFormat.of().formatHex(b);
        return AUTHORIZE + "?response_type=code&client_id=" + enc(c.getProperty("client_id").trim()) + "&redirect_uri=" + enc(c.getProperty("redirect_uri").trim())
                + "&token_content_type=jwt&state=" + state;
    }

    /** The code ANAF gave after the person authorised (alone, or inside the address the browser was sent to). */
    static synchronized void exchange(String codeOrAddress) throws Exception {
        Properties c = config();
        if (c == null) throw new IllegalStateException("Lipseste " + configFile());
        String code = codeOrAddress.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[?&]code=([^&#\\s]+)").matcher(code);
        if (m.find()) {
            code = java.net.URLDecoder.decode(m.group(1), StandardCharsets.UTF_8);
            java.util.regex.Matcher st = java.util.regex.Pattern.compile("[?&]state=([^&#\\s]+)").matcher(codeOrAddress);
            if (state == null || !st.find() || !st.group(1).equals(state)) throw new IllegalArgumentException("Adresa nu este raspunsul la cererea facuta de aici");
        }
        if (code.isEmpty() || code.contains(" ")) throw new IllegalArgumentException("Lipseste codul de autorizare");
        store(token(c, "grant_type=authorization_code&code=" + enc(code) + "&redirect_uri=" + enc(c.getProperty("redirect_uri").trim()) + "&token_content_type=jwt"));
        state = null;
    }

    /** The access token, renewed when it is near its end; null when there is no authorisation. */
    static synchronized String bearer() {
        Properties t = read(tokenFile());
        String access = t.getProperty("access_token", "");
        if (access.isBlank()) return null;
        Instant now = Instant.now();
        if (now.isAfter(instant(t, "access_expires_at").minus(Duration.ofDays(RENEW_BEFORE_DAYS)))) {
            if (!refresh() && now.isAfter(instant(t, "access_expires_at"))) return null;
            access = read(tokenFile()).getProperty("access_token", "");
        }
        return access.isBlank() ? null : access;
    }

    /** A new pair of tokens from the refresh token; false when ANAF refuses or cannot be reached. */
    static synchronized boolean refresh() {
        Properties c = config();
        Properties t = read(tokenFile());
        String refresh = t.getProperty("refresh_token", "");
        if (c == null || refresh.isBlank()) return false;
        try {
            store(token(c, "grant_type=refresh_token&refresh_token=" + enc(refresh)));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static JsonObject token(Properties c, String form) throws Exception {
        String basic = Base64.getEncoder().encodeToString((c.getProperty("client_id").trim() + ":" + c.getProperty("client_secret").trim()).getBytes(StandardCharsets.UTF_8));
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(TOKEN)).timeout(Duration.ofSeconds(60)).header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        Object body = r.statusCode() == 200 ? JsonParser.parse(r.body()) : null;
        if (!(body instanceof JsonObject o) || o.optString("access_token").isBlank()) {
            throw new IOException("ANAF nu a dat tokenul (raspuns " + r.statusCode() + ")");
        }
        return o;
    }

    private static void store(JsonObject o) throws IOException {
        Properties t = read(tokenFile());
        Instant now = Instant.now();
        t.setProperty("access_token", o.optString("access_token"));
        if (!o.optString("refresh_token").isBlank()) {
            t.setProperty("refresh_token", o.optString("refresh_token"));
            t.setProperty("refresh_expires_at", now.plus(Duration.ofDays(REFRESH_DAYS)).toString());
        }
        t.setProperty("access_expires_at", now.plus(Duration.ofDays(ACCESS_DAYS)).toString());
        t.setProperty("obtained_at", now.toString());
        File f = tokenFile(), tmp = new File(f.getPath() + ".part");
        Files.deleteIfExists(tmp.toPath());
        try {
            Files.createFile(tmp.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException windows) {
            Files.createFile(tmp.toPath());
        }
        try (Writer w = Files.newBufferedWriter(tmp.toPath(), StandardCharsets.UTF_8)) {
            t.store(w, null);
        }
        Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
