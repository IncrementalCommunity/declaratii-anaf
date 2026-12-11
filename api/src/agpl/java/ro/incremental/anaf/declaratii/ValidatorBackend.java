/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import dec.Validation;
import pdf.PdfCreation;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** AGPL edition bridge to ANAF's validator and PDF creator classes (dec.Validation, pdf.PdfCreation). */
final class ValidatorBackend {

    record RunOutcome(Result result, String validatorVersion, String pdfVersion, boolean failed) {
    }

    private ValidatorBackend() {
    }

    static boolean available() {
        return true;
    }

    static ClassLoader sharedClassLoader(FormRegistry registry) {
        return FormRegistry.class.getClassLoader();
    }

    static boolean sharedJarsPatched() {
        try (var in = FormRegistry.class.getClassLoader().getResourceAsStream("dec/DECValidatorRoot.class")) {
            return in != null && new String(in.readAllBytes(), StandardCharsets.ISO_8859_1)
                    .contains("ro/incremental/anaf/memio/");
        } catch (IOException e) {
            return false;
        }
    }

    static Result runCurrent(String xml, String declName, boolean createPdf) {
        FormRegistry registry = FormRegistry.get();
        FormRegistry.Version v = registry.find(declName, "latest");
        if (v == null) return new Result("Tip declaratie necunoscut \"" + declName + "\"", Result.TIP_DECLARATIE_NECUNOSCUT);
        try {
            FormRegistry.Loaded loaded = registry.load(v);
            return run(loaded, xml, declName.toLowerCase(Locale.ROOT), createPdf, null, null).result();
        } catch (RuntimeException e) {
            return new Result(e.toString(), Result.UNKNOWN_ERROR);
        }
    }

    static RunOutcome run(FormRegistry.Loaded loaded, String xml, String declName, boolean wantPdf,
                          String zipPath, Long optionMask) {
        try {
            Validation validator = newValidator(loaded);
            PdfCreation creator = wantPdf ? newPdfCreator(loaded) : null;
            String validatorVersion = null, pdfVersion = null;
            try { validatorVersion = validator.getLastVersion(); } catch (Throwable ignored) { }
            try { if (creator != null) pdfVersion = creator.getLastVersion(); } catch (Throwable ignored) { }
            if (optionMask != null) validator.useOptions(optionMask);
            Result result = fromXml(xml, declName, validator, creator, zipPath, loaded.inMemory());
            boolean failed = result.resultCode == Result.UNKNOWN_ERROR && !result.hasPdf();
            return new RunOutcome(result, validatorVersion, pdfVersion, failed);
        } catch (Throwable e) {
            return new RunOutcome(new Result(e.getClass().getSimpleName() + ": " + e.getMessage(), Result.UNKNOWN_ERROR),
                    null, null, true);
        }
    }

    static Response options(FormRegistry.Version v) {
        JsonObject out = new JsonObject();
        out.put("form", v.form);
        out.put("version", v.id);
        JsonArray list = new JsonArray();
        try {
            FormRegistry.Loaded loaded = FormRegistry.get().load(v);
            dec.Options[] opts = newValidator(loaded).getOptions();
            if (opts != null) {
                for (dec.Options o : opts) {
                    JsonObject j = new JsonObject();
                    j.put("value", o._options);
                    j.put("name", o._name);
                    if (o._comments != null) j.put("comments", o._comments);
                    list.put(j);
                }
            }
            PdfCreation creator = newPdfCreator(loaded);
            if (creator != null) {
                int zip = creator.getZipOption();
                out.put("zip", zip < 0 ? "not-allowed" : zip == 0 ? "optional" : "required");
            }
        } catch (Throwable e) {
            return FormsWebService.error(500, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        out.put("options", list);
        return FormsWebService.json(200, out);
    }

    static int zipOption(FormRegistry.Version v) {
        try {
            PdfCreation creator = newPdfCreator(FormRegistry.get().load(v));
            return creator == null ? -1 : creator.getZipOption();
        } catch (Throwable e) {
            return 0;
        }
    }

    private static Validation newValidator(FormRegistry.Loaded loaded) throws ReflectiveOperationException {
        String pkg = loaded.version.form.toLowerCase(Locale.ROOT) + "validator";
        return (Validation) Class.forName(pkg + ".Validator", true, loaded.loader()).getDeclaredConstructor().newInstance();
    }

    private static PdfCreation newPdfCreator(FormRegistry.Loaded loaded) throws ReflectiveOperationException {
        if (loaded.version.pdfJar == null) return null;
        String pkg = loaded.version.form.toLowerCase(Locale.ROOT);
        return (PdfCreation) Class.forName(pkg + ".PdfCreator", true, loaded.loader()).getDeclaredConstructor().newInstance();
    }

    private static Result fromXml(String xml, String declName, Validation validator, PdfCreation pdfCreation,
                                  String zipFile, boolean inMemory) {
        String folder = null;
        try {
            byte[] xmlBytes = xml.getBytes(StandardCharsets.UTF_8);
            String zip = zipFile == null ? "" : zipFile;
            if (inMemory) {
                folder = MemBridge.newRoot();
                MemBridge.put(folder + declName + ".xml", xmlBytes);
                if (zipFile != null) {
                    zip = folder + new File(zipFile).getName();
                    MemBridge.put(zip, Files.readAllBytes(Path.of(zipFile)));
                }
            } else {
                folder = Result.newFolder().getAbsolutePath() + File.separator;
                Files.write(Path.of(folder + declName + ".xml"), xmlBytes);
            }
            return runWithLock(validator, pdfCreation, folder + declName + ".xml", declName, zip, folder, inMemory);
        } catch (Throwable e) {
            e.printStackTrace();
            return new Result(String.valueOf(e.getMessage()), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    private static Result runWithLock(Validation validator, PdfCreation pdfCreation, String xmlPath, String declName,
                                      String zip, String folder, boolean inMemory) {
        try {
            return Result.withAnafLock(() -> runLocked(validator, pdfCreation, xmlPath, declName, zip, folder, inMemory));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result("Validarea a fost intrerupta", Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        } catch (IllegalStateException e) {
            return new Result(e.getMessage(), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        } catch (Exception e) {
            return new Result(String.valueOf(e.getMessage()), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    private static Result runLocked(Validation validator, PdfCreation pdfCreation, String xmlPath, String declName,
                                    String zip, String folder, boolean inMemory) {
        String errPath = xmlPath + ".err.txt";
        String pdfPath = xmlPath + ".pdf";
        try {
            String finalMessage = "";
            String newLine = System.lineSeparator();

            int returnCode = validator.parseDocument(xmlPath, errPath);

            switch (returnCode) {
                case Result.PERIOADA_RAPORTARE_ERONATA:
                    finalMessage += "Perioada raportare eronata \"" + declName + "\" " + newLine;
                    break;
                case Result.TIP_DECLARATIE_NECUNOSCUT:
                    finalMessage += "Tip declaratie necunoscut \"" + declName + "\" " + newLine;
                    break;
                case Result.FISIER_VALID:
                    finalMessage += "Validare fara erori " + newLine;
                    break;
                default:
                    String errors = readText(errPath, inMemory);
                    if (returnCode > Result.FISIER_VALID) {
                        finalMessage += "Atentionari la validare fisier " + newLine + errors;
                        break;
                    }
                    if (returnCode > Result.PERIOADA_RAPORTARE_ERONATA) {
                        finalMessage += "Erori la validare fisier " + newLine + errors;
                        break;
                    }
                    finalMessage += "Erori la validare fisier; cod eroare=" + returnCode + newLine;
                    break;
            }

            if (returnCode >= Result.FISIER_VALID && pdfCreation != null) {
                String pdfError = pdfCreation.createPdf(validator.getInfo(), pdfPath, xmlPath, zip);
                if (pdfError != null && !pdfError.isEmpty()) {
                    finalMessage += "Eroare la crearea PDF: " + pdfError + newLine;
                    return new Result(finalMessage, returnCode, declName, inMemory, null, folder);
                }
                return new Result(finalMessage, returnCode, declName, inMemory, pdfPath, folder);
            }
            return new Result(finalMessage, returnCode, declName, inMemory, null, folder);
        } catch (Throwable e) {
            e.printStackTrace();
            return new Result(String.valueOf(e.getMessage()), Result.UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    /** The validator's error report, one line per finding, each ending in a line break. */
    private static String readText(String path, boolean inMemory) throws IOException {
        byte[] bytes = inMemory ? MemBridge.get(path) : (new File(path).isFile() ? Files.readAllBytes(Path.of(path)) : null);
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder out = new StringBuilder();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\r?\\n", -1)) {
            out.append(line).append(System.lineSeparator());
        }
        String s = out.toString();
        return s.endsWith(System.lineSeparator() + System.lineSeparator())
                ? s.substring(0, s.length() - System.lineSeparator().length()) : s;
    }
}
