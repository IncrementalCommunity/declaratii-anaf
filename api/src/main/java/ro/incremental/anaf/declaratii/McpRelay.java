/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;

/**
 * The MCP over stdio hands its tool calls to the desktop app in the tray, when that app runs. An assistant installed
 * from the Microsoft Store (Claude Desktop) starts "mcp" inside its own package, and Windows then quietly puts what
 * that process writes under AppData into a hidden folder of the package: the documents folder, the archive and the
 * settings would not be the ones the person sees. The tray app runs outside the package, so it writes where Folders
 * says. Everything else (initialize, the list of tools) stays in the stdio process, and so does a call when the tray
 * app does not run, is another version, or the environment fixes a folder (ANAF_OUTPUT, ANAF_ARCHIVE) that the tray
 * app would not know. ANAF_MCP_LOCAL=1 keeps every call local.
 *
 * The files the assistant names as input (attachments, a scanned contract) go along inside the call, as the stdio
 * process reads them: the tray app may not see a file the package wrote under AppData.
 */
final class McpRelay {

    /** The arguments that name input files. */
    static final List<String> FILE_ARGS = List.of("attachments", "contract_files");
    private static final String FILES = "_files";
    private static final long MAX_BYTES = 64L << 20;

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private static volatile String target;
    private static volatile long checkedAt;

    private McpRelay() {
    }

    /** The tray app's address when calls may go there, else null; asked again at most every 30 seconds. */
    static String target() {
        if ("1".equals(System.getenv("ANAF_MCP_LOCAL")) || Folders.env(Folders.Kind.DOCUMENTS) != null || Folders.env(Folders.Kind.ARCHIVE) != null) return null;
        long now = System.currentTimeMillis();
        if (now - checkedAt < 30_000) return target;
        checkedAt = now;
        String base = Desktop.base();
        try {
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/version")).timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Object v = r.statusCode() == 200 ? JsonParser.parse(r.body()) : null;
            boolean same = v instanceof JsonObject o && "easyforme.ro".equals(o.optString("app"))
                    && o.optString("version").equals(System.getProperty("jpackage.app-version", ""));
            target = same ? base : null;
        } catch (Exception e) {
            target = null;
        }
        return target;
    }

    /** One tools/call sent to the tray app; null when it could not be reached (the call is then done here). */
    static Object forward(JsonObject msg) {
        String base = target();
        if (base == null) return null;
        try {
            JsonObject copy = (JsonObject) JsonParser.parse(msg.toString());
            embedFiles(copy);
            HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(base + "/mcp")).timeout(Duration.ofMinutes(10))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(copy.toString(), StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (r.statusCode() != 200) {
                checkedAt = 0;
                return null;
            }
            return JsonParser.parse(r.body());
        } catch (Exception e) {
            checkedAt = 0;   // ask again next time; this one is done here
            return null;
        }
    }

    /** Puts the input files the stdio process can read into the call's arguments, under _files (path -> base64). */
    static void embedFiles(JsonObject msg) throws IOException {
        JsonObject params = msg.optJSONObject("params");
        JsonObject args = params == null ? null : params.optJSONObject("arguments");
        if (args == null) return;
        JsonObject files = new JsonObject();
        long total = 0;
        for (String key : FILE_ARGS) {
            Object v = args.get(key);
            List<Object> paths = v instanceof JsonArray a ? a : v instanceof String s ? List.of(s) : List.of();
            for (Object p : paths) {
                if (p == null) continue;
                File f = new File(p.toString().replaceFirst("^~", System.getProperty("user.home")));
                if (!f.isFile() || files.has(p.toString())) continue;
                total += f.length();
                if (total > MAX_BYTES) throw new IOException("fisiere prea mari pentru a fi trimise aplicatiei");
                files.put(p.toString(), Base64.getEncoder().encodeToString(Files.readAllBytes(f.toPath())));
            }
        }
        if (!files.isEmpty()) args.put(FILES, files);
    }

    /**
     * The tray app's side: the files that came inside the call are written to a folder of their own, and the
     * arguments name those copies; the folder is deleted after the call.
     */
    static Path unpackFiles(JsonObject args) throws IOException {
        if (!(args.remove(FILES) instanceof JsonObject files) || files.isEmpty()) return null;
        Path dir = Files.createTempDirectory("easyforme-mcp");
        int n = 0;
        java.util.Map<String, String> renamed = new java.util.HashMap<>();
        for (var e : files.entrySet()) {
            String name = Path.of(e.getKey().replace('\\', '/').replaceAll(".*/", "")).getFileName().toString().replaceAll("[\\\\/:*?\"<>|]", "_");
            Path sub = Files.createDirectories(dir.resolve(String.valueOf(n++)));   // two files of the same name keep both
            Path copy = sub.resolve(name.isBlank() ? "fisier" : name);
            Files.write(copy, Base64.getDecoder().decode(e.getValue().toString()));
            renamed.put(e.getKey(), copy.toString());
        }
        for (String key : FILE_ARGS) {
            Object v = args.get(key);
            if (v instanceof JsonArray a) {
                for (int i = 0; i < a.size(); i++) if (a.get(i) != null && renamed.containsKey(a.get(i).toString())) a.set(i, renamed.get(a.get(i).toString()));
            } else if (v instanceof String s && renamed.containsKey(s)) {
                args.put(key, renamed.get(s));
            }
        }
        return dir;
    }
}
