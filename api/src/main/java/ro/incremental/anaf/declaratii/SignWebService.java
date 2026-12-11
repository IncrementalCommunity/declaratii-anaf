/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Locale;

/**
 * DUKIntegrator's signing and PDF check, over HTTP. Signing runs on the machine the card is plugged into: this service.
 *
 *   GET  /sign/tokens                          the card configurations (*.cfg) and whether their driver is on this machine
 *   POST /forms/sign?form=&version=&options=   multipart: file (XML), pin, token, [zip], [certificate] -> signed PDF
 *   POST /pdf/sign                             multipart: file (PDF), pin, token, [certificate] -> signed PDF
 *   POST /pdf/check?form=                      multipart: file (PDF) -> structure, attachment, signature and the XML inside
 *
 * With several certificates on the card and none named, the answer is 409 with the list to choose from.
 * Calls from another machine need the bearer token (see AccessFilter); without ANAF_TOKEN they cannot sign.
 *
 * The *.cfg files are DUKIntegrator's: "library" is the card's PKCS#11 driver (.dll, .so or .dylib), "algorithm" may be
 * sunpkcs11 (default), mscapi (Windows) or p12 (then "library" is a .p12 file next to the cfg). Their folder is
 * ANAF_SIGN_CONFIG, else the gui module's config folder.
 */
public class SignWebService {

    public Response tokens() {
        File dir = configDir();
        JsonArray out = new JsonArray();
        File[] cfgs = dir == null ? null : dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".cfg"));
        if (cfgs != null) {
            java.util.Arrays.sort(cfgs);
            for (File cfg : cfgs) {
                JsonObject o = new JsonObject();
                String library = null, algorithm = null;
                try {
                    for (String line : Files.readAllLines(cfg.toPath(), java.nio.charset.StandardCharsets.ISO_8859_1)) {
                        line = line.trim();
                        if (line.startsWith("library=")) library = line.substring(8).trim();
                        if (line.startsWith("algorithm=")) algorithm = line.substring(10).trim().replace("!", "");
                    }
                } catch (IOException ignored) {
                }
                String name = cfg.getName().substring(0, cfg.getName().length() - 4);
                o.put("token", name);
                if (library != null) o.put("library", library);
                o.put("algorithm", algorithm == null ? "sunpkcs11" : algorithm);
                File lib = library == null ? null : new File(library);
                if (lib != null && !lib.isAbsolute()) lib = new File(dir, library);
                o.put("driverFound", "mscapi".equals(algorithm) ? isWindows() : lib != null && lib.isFile());
                out.put(o);
            }
        }
        JsonObject auto = new JsonObject();
        auto.put("token", AUTO);
        auto.put("algorithm", "sunpkcs11");
        auto.put("drivers", new JsonArray(ro.incremental.anaf.common.Pkcs11Drivers.candidates(null, null)));
        out.add(0, auto);
        JsonObject r = new JsonObject();
        r.put("configFolder", dir == null ? null : dir.getAbsolutePath());
        r.put("tokens", out);
        return FormsWebService.json(200, r);
    }
    public Response signXml(String form, String version,
                            String options,
                            InputStream file, InputStream zip,
                            String pin, String token,
                            String certificate) {
        if (file == null) return FormsWebService.error(400, "Lipseste fisierul XML");
        Response bad = checkCard(pin, token);
        if (bad != null) return bad;
        File zipFile = null;
        try {
            String xml = FormsWebService.read(file);
            zipFile = FormsWebService.saveTemp(zip, ".zip");
            FormsWebService.Prepared p = FormsWebService.prepare(form, version, xml, true, zipFile, options);
            if (p.error != null) return p.error;
            try {
                Result r = p.chosen.result;
                if (!r.hasPdf()) {
                    return FormsWebService.json(422, p.out);
                }
                // the signed PDF goes next to the PDF: in memory when the request is, else in its private folder
                String name = p.chosen.version.form.toLowerCase(Locale.ROOT) + "-semnat.pdf";
                String signed = r.folder + name;
                Response failed = sign(r.pdfPath, signed, pin, token, certificate, p.out);
                if (failed != null) return failed;
                return FormsWebService.pdfResponse(read(signed), p, name);
            } finally {
                p.chosen.result.cleanup();
            }
        } catch (IOException e) {
            return FormsWebService.error(400, "Fisierul nu poate fi citit: " + e.getMessage());
        } finally {
            FormsWebService.deleteTemp(zipFile);
        }
    }
    public Response signPdf(InputStream file, String pin,
                            String token, String certificate) {
        if (file == null) return FormsWebService.error(400, "Lipseste fisierul PDF");
        Response bad = checkCard(pin, token);
        if (bad != null) return bad;
        // the PDF and its signed copy only ever exist in memory (in a private folder on disk without memio)
        String root;
        try {
            root = FormRegistry.IN_MEMORY ? MemBridge.newRoot()
                    : java.nio.file.Files.createTempDirectory("anaf-sign").toString() + File.separator;
        } catch (IOException e) {
            return FormsWebService.error(500, "Nu pot crea folderul de lucru: " + e.getMessage());
        }
        try {
            byte[] bytes = file.readAllBytes();
            if (bytes.length == 0) return FormsWebService.error(400, "Fisierul PDF este gol");
            if (FormRegistry.IN_MEMORY) MemBridge.put(root + "declaratie.pdf", bytes);
            else Files.write(java.nio.file.Path.of(root + "declaratie.pdf"), bytes);
            Response failed = sign(root + "declaratie.pdf", root + "declaratie-semnat.pdf", pin, token, certificate, new JsonObject());
            if (failed != null) return failed;
            return Response.ok(read(root + "declaratie-semnat.pdf"), "application/pdf")
                    .header("Content-Disposition", "attachment; filename=\"declaratie-semnat.pdf\"").build();
        } catch (IOException e) {
            return FormsWebService.error(400, "Fisierul nu poate fi citit: " + e.getMessage());
        } finally {
            if (FormRegistry.IN_MEMORY) MemBridge.release(root);
            else {
                File[] left = new File(root).listFiles();
                if (left != null) for (File f : left) f.delete();
                new File(root).delete();
            }
        }
    }

    /** DUKIntegrator's PDF validation: structure, attachment and signature, then the XML inside, validated. */
    public Response check(String form, InputStream file) {
        return SignBackend.check(form, file);
    }

    // ------------------------------------------------------------------

    /** A file the signing wrote, in memory or on disk. */
    static byte[] read(String path) throws IOException {
        if (MemBridge.isMem(path)) return MemBridge.get(path);
        return Files.readAllBytes(java.nio.file.Path.of(path));
    }

    static boolean exists(String path) {
        return MemBridge.isFile(new File(path));
    }

    /** The card "*autoDetect": no .cfg chosen; the first PKCS#11 driver on this computer that sees a card is used. */
    static final String AUTO = "*autoDetect";

    /** Signs pdf into signed; null when it worked, else the answer to send. */
    static Response sign(String pdf, String signed, String pin, String token, String certificate, JsonObject out) {
        return SignBackend.sign(pdf, signed, pin, token, certificate, out);
    }

    static Response checkCard(String pin, String token) {
        File dir = configDir();
        if (dir == null) return FormsWebService.error(500, "Nu gasesc folderul cu fisierele .cfg ale cardurilor (ANAF_SIGN_CONFIG)");
        if (AUTO.equalsIgnoreCase(String.valueOf(token).trim())) {
            if (pin == null || pin.isEmpty()) return FormsWebService.error(400, "Lipseste PIN-ul");
            return null;
        }
        if (FormsWebService.blank(token) || !token.matches("[A-Za-z0-9_.-]+") || !new File(dir, token + ".cfg").isFile()) {
            return FormsWebService.error(400, "Card necunoscut: " + token + " (vezi /sign/tokens)");
        }
        if (pin == null || pin.isEmpty()) return FormsWebService.error(400, "Lipseste PIN-ul");
        return null;
    }

    /** ANAF_SIGN_CONFIG, else DUKIntegrator/config found from the working folder upwards, else the package's config/, else ./config. */
    static File configDir() {
        String env = System.getenv("ANAF_SIGN_CONFIG");
        if (env != null && !env.trim().isEmpty()) return new File(env.trim()).getAbsoluteFile();
        for (File dir = new File("").getAbsoluteFile(); dir != null; dir = dir.getParentFile()) {
            File c = new File(dir, "DUKIntegrator/config");
            if (c.isDirectory()) return c;
        }
        String installedCfg = DukGui.installedConfigPath();
        if (System.getProperty("duk.installed") != null && installedCfg != null) {
            return new File(installedCfg);   // the desktop application: the card settings in the user's folder
        }
        File home = FormRegistry.packageHome();
        if (home != null && new File(home, "config").isDirectory()) return new File(home, "config");
        File jars = FormRegistry.jarFolder();
        if (jars != null && new File(jars, "config").isDirectory()) return new File(jars, "config");
        File local = new File("config").getAbsoluteFile();
        return local.isDirectory() ? local : null;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
