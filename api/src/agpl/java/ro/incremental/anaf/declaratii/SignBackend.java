/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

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

/** AGPL edition bridge to DUKIntegrator's PDF signing and verification (pdf.Sign, pdf.VPdf, general.Integrator). */
final class SignBackend {

    private static final Object CARD = new Object();   // one signing at a time: a card has one session
    private static volatile boolean paramsReady;

    private SignBackend() {
    }

    static boolean available() {
        return true;
    }

    static Response sign(String pdf, String signed, String pin, String token, String certificate, JsonObject out) {
        File direct = new File(token);
        File cfgDir = SignWebService.configDir();
        File cfg = direct.isFile() ? direct : new File(cfgDir, token + ".cfg");
        if (SignWebService.AUTO.equalsIgnoreCase(token.trim())) {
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
        File baseDir = direct.isFile() ? cfg.getParentFile() : cfgDir;
        Chooser chooser = new Chooser(certificate);
        String error;
        synchronized (CARD) {
            Sign s = new Sign(null, (baseDir == null ? "" : baseDir.getAbsolutePath() + File.separator));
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
        if (error != null && !error.isEmpty() || !SignWebService.exists(signed)) {
            out.put("resultCode", -200);
            out.put("message", "Eroare semnare PDF: " + (error == null ? "PDF-ul semnat nu a fost creat" : error));
            return FormsWebService.json(422, out);
        }
        return null;
    }

    static Response check(String form, InputStream file) {
        if (file == null) return FormsWebService.error(400, "Lipseste fisierul PDF");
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
            File cfg = SignWebService.configDir();
            initParams(cfg);
            File formJars = currentJarsFolder(decl);
            int code = Result.withAnafLock(() -> {
                Integrator integrator = new Integrator();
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

    private static synchronized void initParams(File cfg) {
        if (paramsReady) return;
        File props = cfg == null ? null : new File(cfg, "config.properties");
        try {
            if (props == null || !props.isFile()) {
                try (InputStream in = SignBackend.class.getResourceAsStream("/duk/config.properties")) {
                    if (in == null) return;
                    props = File.createTempFile("duk-config", ".properties");
                    props.deleteOnExit();
                    Files.copy(in, props.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
            dec.Params.init(props.getAbsolutePath());
            paramsReady = true;
        } catch (IOException e) {
            System.err.println("declaratii-anaf: config.properties: " + e.getMessage());
        }
    }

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
            return chosen;
        }

        @Override
        public String chooseZipFile(String xmlFile, int zipOption) {
            return "";
        }
    }
}
