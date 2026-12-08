package ro.incremental.anaf.declaratii;

import general.Integrator;
import pdf.Sign;
import pdf.VPdf;
import ui.CertificateChooser;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.List;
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

    private static final Object CARD = new Object();   // one signing at a time: a card has one session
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
        auto.put("drivers", new JsonArray(pdf.Pkcs11Drivers.candidates(null, null)));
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
            root = FormRegistry.IN_MEMORY ? ro.incremental.anaf.memio.MemIO.newRoot()
                    : java.nio.file.Files.createTempDirectory("anaf-sign").toString() + File.separator;
        } catch (IOException e) {
            return FormsWebService.error(500, "Nu pot crea folderul de lucru: " + e.getMessage());
        }
        try {
            byte[] bytes = file.readAllBytes();
            if (bytes.length == 0) return FormsWebService.error(400, "Fisierul PDF este gol");
            if (FormRegistry.IN_MEMORY) ro.incremental.anaf.memio.MemIO.put(root + "declaratie.pdf", bytes);
            else Files.write(java.nio.file.Path.of(root + "declaratie.pdf"), bytes);
            Response failed = sign(root + "declaratie.pdf", root + "declaratie-semnat.pdf", pin, token, certificate, new JsonObject());
            if (failed != null) return failed;
            return Response.ok(read(root + "declaratie-semnat.pdf"), "application/pdf")
                    .header("Content-Disposition", "attachment; filename=\"declaratie-semnat.pdf\"").build();
        } catch (IOException e) {
            return FormsWebService.error(400, "Fisierul nu poate fi citit: " + e.getMessage());
        } finally {
            if (FormRegistry.IN_MEMORY) ro.incremental.anaf.memio.MemIO.release(root);
            else {
                File[] left = new File(root).listFiles();
                if (left != null) for (File f : left) f.delete();
                new File(root).delete();
            }
        }
    }

    /** DUKIntegrator's PDF validation: structure, attachment and signature, then the XML inside, validated. */
    public Response check(String form, InputStream file) {
        if (file == null) return FormsWebService.error(400, "Lipseste fisierul PDF");
        // DUKIntegrator's check writes next to the PDF (the extracted XML, its errors, a log): a private folder,
        // deleted whole when done
        File folder = null;
        try {
            folder = Result.newFolder();
            File pdf = new File(folder, "declaratie.pdf");
            Files.copy(file, pdf.toPath());
            if (pdf.length() == 0) return FormsWebService.error(400, "Fisierul PDF este gol");
            VPdf v = new VPdf();
            int structure = v.citirePdf(pdf);
            String universal = v.getUniversalCode();
            String decl = FormsWebService.blank(form) ? universal : form.trim();
            JsonObject out = new JsonObject();
            out.put("universalCode", universal == null ? "" : universal);
            out.put("structure", structure == 0 ? "ok" : "eroare");
            out.put("an", v.getAn_r());
            out.put("luna", v.getLuna_r());
            out.put("cif", v.getCif());
            out.put("totalPlata", v.getTotalPlata_A());
            int sig = v.verifySignature(pdf.getAbsolutePath());
            out.put("signature", sig == 0 ? "ok" : sig == 1 ? "atentionare" : "eroare");
            if (v.getRetSignature() != null && !v.getRetSignature().isEmpty()) out.put("signatureMessage", v.getRetSignature());
            if (FormsWebService.blank(decl)) {
                out.put("resultCode", Result.UNKNOWN_ERROR);
                out.put("message", "PDF-ul nu spune ce declaratie este (universalCode lipsa); trimiteti parametrul form");
                return FormsWebService.json(422, out);
            }
            // The rest is DUKIntegrator's own check (current version of the form): attachment, XML, PDF vs. XML.
            File cfg = configDir();
            initParams(cfg);
            File formJars = currentJarsFolder(decl);
            int code = Result.withAnafLock(() -> {
                Integrator integrator = new Integrator();
                // ANAF's Validator and PdfSuperCreator look for <FORM>Validator.jar and <FORM>Pdf.jar beside their own
                // jar; in the service those are in the mirror, in the current version's folder
                if (formJars != null) pointAnafAt(formJars);
                if (cfg != null) integrator.setConfigPath(cfg.getAbsolutePath() + File.separator);
                integrator.setDeclType(decl.toUpperCase(Locale.ROOT));
                int c = integrator.parseDocument(pdf.getAbsolutePath(), pdf.getAbsolutePath() + ".err.txt");
                out.put("message", integrator.getFinalMessage());
                return c;
            });
            out.put("form", decl.toUpperCase(Locale.ROOT));
            out.put("resultCode", code);
            return FormsWebService.json(200, out);
        } catch (Throwable e) {
            return FormsWebService.error(500, e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (folder != null) {
                try (var walk = Files.walk(folder.toPath())) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                } catch (IOException ignored) {
                    // already gone
                }
            }
        }
    }

    // ------------------------------------------------------------------

    /** Signs pdf into signed; null when it worked, else the answer to send. */
    /** A file the signing wrote, in memory or on disk. */
    static byte[] read(String path) throws IOException {
        if (ro.incremental.anaf.memio.MemIO.isMem(path)) return ro.incremental.anaf.memio.MemIO.get(path);
        return Files.readAllBytes(java.nio.file.Path.of(path));
    }

    private static boolean exists(String path) {
        return ro.incremental.anaf.memio.MemIO.file_isFile(new File(path));
    }

    /** The card "*autoDetect": no .cfg chosen; the first PKCS#11 driver on this computer that sees a card is used. */
    static final String AUTO = "*autoDetect";

    static Response sign(String pdf, String signed, String pin, String token, String certificate, JsonObject out) {
        File cfg = new File(configDir(), token + ".cfg");
        if (AUTO.equalsIgnoreCase(token.trim())) {
            // a configuration naming no driver that exists: Sign then takes the first driver that sees a card
            // (one login, so a wrong PIN is tried once, not once per card type)
            try {
                cfg = File.createTempFile("autodetect", ".cfg");
                cfg.deleteOnExit();
                Files.writeString(cfg.toPath(), "name=SmartCard\nlibrary=autodetect\n");
            } catch (IOException e) {
                out.put("resultCode", -200);
                out.put("message", "Eroare semnare PDF: " + e.getMessage());
                return FormsWebService.json(500, out);
            }
        }
        Chooser chooser = new Chooser(certificate);
        String error;
        synchronized (CARD) {
            Sign s = new Sign(null, configDir().getAbsolutePath() + File.separator);
            try {
                error = s.signPdf(pdf, signed, pin, cfg.getAbsolutePath(), chooser);
            } finally {
                try { s.releaseToken(); } catch (Throwable ignored) { }
            }
        }
        if (chooser.choices != null && chooser.chosen == null) {
            out.put("resultCode", -200);
            out.put("message", certificate == null
                    ? "Pe card sunt mai multe certificate: alegeti unul (parametrul certificate)"
                    : "Niciun certificat de pe card nu se potriveste cu: " + certificate);
            out.put("certificates", chooser.choices);
            return FormsWebService.json(409, out);
        }
        if (error != null && !error.isEmpty() || !exists(signed)) {
            out.put("resultCode", -200);
            out.put("message", "Eroare semnare PDF: " + (error == null ? "PDF-ul semnat nu a fost creat" : error));
            return FormsWebService.json(422, out);
        }
        return null;
    }

    private static volatile boolean paramsReady;

    /** DUKIntegrator reads its settings (config.properties) through dec.Params, which must be loaded once. */
    /** The mirror folder of the form's current version (its jars fetched first in a lazy mirror), or null. */
    private static File currentJarsFolder(String form) {
        FormRegistry registry = FormRegistry.get();
        FormRegistry.Version v = registry.find(form, "latest");
        if (v == null || v.validatorPath == null) return null;
        File validator = registry.file(v.validatorPath);
        if (v.pdfPath != null) registry.file(v.pdfPath);
        return validator == null ? null : validator.getParentFile();
    }

    private static void pointAnafAt(File dir) {
        String path = dir.getAbsolutePath() + File.separator;
        for (String[] f : new String[][]{{"validator.Validator", "_libPath"}, {"validator.Validator", "_rootPath"}, {"pdf.PdfSuperCreator", "_libPath"}}) {
            try {
                java.lang.reflect.Field field = Class.forName(f[0]).getDeclaredField(f[1]);
                field.setAccessible(true);
                field.set(null, path);
            } catch (ReflectiveOperationException | RuntimeException e) {
                System.err.println("declaratii-anaf: " + f[0] + "." + f[1] + ": " + e);
            }
        }
    }

    /**
     * DUKIntegrator's settings (config.properties), which the PDF check reads: from the card folder when it has them,
     * else the copy built into the service (a card folder of .cfg files alone, as in a downloaded package).
     */
    private static synchronized void initParams(File cfg) {
        if (paramsReady) return;
        File props = cfg == null ? null : new File(cfg, "config.properties");
        try {
            if (props == null || !props.isFile()) {
                try (InputStream in = SignWebService.class.getResourceAsStream("/duk/config.properties")) {
                    if (in == null) return;
                    props = File.createTempFile("duk-config", ".properties");
                    props.deleteOnExit();
                    java.nio.file.Files.copy(in, props.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            dec.Params.init(props.getAbsolutePath());
            paramsReady = true;
        } catch (IOException e) {
            System.err.println("declaratii-anaf: config.properties: " + e.getMessage());
        }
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
        if (System.getProperty("duk.installed") != null && general.Main._configPath != null) {
            return new File(general.Main._configPath);   // the desktop application: the card settings in the user's folder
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

    /** Picks the certificate named in the request: by alias, serial number (hex) or a piece of the subject. */
    static final class Chooser implements CertificateChooser {
        private final String wanted;
        JsonArray choices;
        Sign.CertAlias chosen;

        Chooser(String wanted) {
            this.wanted = FormsWebService.blank(wanted) ? null : wanted.trim();
        }

        @Override
        public Sign.CertAlias chooseCertificate(List col) {
            choices = new JsonArray();
            List<Sign.CertAlias> matches = new ArrayList<>();
            for (Object o : col) {
                Sign.CertAlias c = (Sign.CertAlias) o;
                X509Certificate x = c._cert;
                JsonObject j = new JsonObject();
                j.put("alias", c._alias);
                j.put("subject", x.getSubjectX500Principal().getName());
                j.put("issuer", x.getIssuerX500Principal().getName());
                j.put("serial", x.getSerialNumber().toString(16));
                j.put("notAfter", x.getNotAfter().toInstant().toString());
                choices.put(j);
                if (wanted != null && (wanted.equals(c._alias) || wanted.equalsIgnoreCase(x.getSerialNumber().toString(16))
                        || x.getSubjectX500Principal().getName().toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT)))) {
                    matches.add(c);
                }
            }
            if (matches.size() == 1) chosen = matches.get(0);
            return chosen;   // null makes Sign stop with an error; the 409 lists the choices
        }

        @Override
        public String chooseZipFile(String xmlFile, int zipOption) {
            return "";
        }
    }
}
