/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Validates every declaration in a folder and leaves, next to each one (or in --out):
 *
 *   name.pdf          the PDF, when the declaration has no errors (name-semnat.pdf with --sign)
 *   name.wrn.txt      the validator's warnings, when there are some (the PDF is still made)
 *   name.err.txt      why it was refused, when it has errors (no PDF)
 *   name.ok.txt       with --validate-only, when it has no errors (no PDF is made)
 *
 * A declaration whose result is newer than it is skipped, so a cron job can run this as often as it likes; --force
 * redoes everything. The exit code is 0 when every declaration passed, 1 when at least one was refused, 2 for a usage
 * or setup error, or when signing fails: the run stops there, since a wrong PIN tried on every file would lock the card.
 *
 *   bin/api batch <folder> [--recursive] [--out <folder>] [--form D300] [--version D300_27]
 *                      [--sign <card>] [--certificate <alias|serial|subject>] [--force] [--validate-only]
 *
 * The card's PIN comes from ANAF_PIN or from the file named by ANAF_PIN_FILE, never from the command line (where
 * other users could see it). Files are .xml, or .zip holding one XML; a name.zip beside name.xml is instead attached
 * to name.xml's PDF (C168). Same settings as the service (ANAF_MIRROR,
 * ANAF_SIGN_CONFIG, ANAF_IN_MEMORY, ...).
 */
public final class Batch {

    private Batch() {
    }

    public static void main(String[] args) throws Exception {
        String folder = null, out = null, form = null, version = null, token = null, certificate = null;
        boolean recursive = false, force = false, validateOnly = false;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--recursive", "-r" -> recursive = true;
                case "--force" -> force = true;
                case "--validate-only" -> validateOnly = true;
                case "--out" -> out = args[++i];
                case "--form" -> form = args[++i];
                case "--version" -> version = args[++i];
                case "--sign" -> token = args[++i];
                case "--certificate" -> certificate = args[++i];
                case "-h", "--help" -> {
                    usage();
                    return;
                }
                default -> {
                    if (a.startsWith("-") || folder != null) {
                        System.err.println("Parametru necunoscut: " + a);
                        usage();
                        System.exit(2);
                    }
                    folder = a;
                }
            }
        }
        if (folder == null || !new File(folder).isDirectory()) {
            System.err.println(folder == null ? "Lipseste folderul" : "Nu este un folder: " + folder);
            usage();
            System.exit(2);
        }
        String pin = null;
        if (token != null) {
            pin = pin();
            Response bad = SignWebService.checkCard(pin, token);
            if (bad != null) {
                System.err.println(bad.entity);
                System.exit(2);
            }
        }

        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = recursive ? Files.walk(Path.of(folder)) : Files.list(Path.of(folder))) {
            s.filter(Files::isRegularFile).filter(p -> {
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                return (n.endsWith(".xml") || n.endsWith(".zip")) && !n.startsWith(".");
            }).sorted().forEach(files::add);
        }
        // name.zip beside name.xml is not a declaration: it holds the documents to attach to name.xml's PDF
        // (C168: the lease contract), as with the official DUKIntegrator
        files.removeIf(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip") && attachmentOf(p) != null);

        int ok = 0, warned = 0, refused = 0, skipped = 0;
        for (Path in : files) {
            Path dir = out == null ? in.getParent() : Path.of(out).resolve(Path.of(folder).relativize(in.getParent()));
            Files.createDirectories(dir);
            String base = in.getFileName().toString().replaceAll("(?i)\\.(xml|zip)$", "");
            Path pdf = dir.resolve(base + (token != null ? "-semnat.pdf" : ".pdf"));
            Path err = dir.resolve(base + ".err.txt");
            Path wrn = dir.resolve(base + ".wrn.txt");
            long changed = Files.getLastModifiedTime(in).toMillis();
            Path attached = in.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml") ? attachment(in) : null;
            if (attached != null) changed = Math.max(changed, Files.getLastModifiedTime(attached).toMillis());
            Path ok_ = dir.resolve(base + ".ok.txt");
            boolean done = validateOnly ? newer(ok_, changed) || newer(wrn, changed) : newer(pdf, changed);
            if (!force && (done || newer(err, changed))) {
                skipped++;
                continue;
            }
            Files.deleteIfExists(err);
            Files.deleteIfExists(wrn);
            Files.deleteIfExists(ok_);

            String outcome;
            try {
                outcome = one(in, form, version, token, pin, certificate, validateOnly, pdf, err, wrn, ok_);
            } catch (Exception e) {
                write(err, -9, e.getClass().getSimpleName() + ": " + e.getMessage(), in);
                outcome = "refused";
            }
            if (outcome.equals("card")) {
                // a wrong PIN repeated for every file would lock the card: stop at the first signing failure
                System.out.println(String.format("%-8s %s", "refused", in));
                System.err.println("Semnarea a esuat (vezi " + err + "); opresc rularea batch ca sa nu blochez cardul cu PIN-ul gresit.");
                System.exit(2);
            }
            switch (outcome) {
                case "ok" -> ok++;
                case "warned" -> warned++;
                default -> refused++;
            }
            System.out.println(String.format("%-8s %s", outcome, in));
        }
        System.out.println("declaratii-anaf batch: " + files.size() + " fisiere; " + ok + " fara erori, " + warned
                + " cu atentionari, " + refused + " respinse, " + skipped + " neschimbate");
        System.exit(refused > 0 ? 1 : 0);
    }

    /** For name.zip, the name.xml beside it (any case), or null. */
    private static Path attachmentOf(Path zip) {
        String base = zip.getFileName().toString().replaceAll("(?i)\\.zip$", "");
        return sibling(zip, base + ".xml");
    }

    /** For name.xml, the name.zip beside it (any case): the documents to attach to its PDF, or null. */
    private static Path attachment(Path xml) {
        String base = xml.getFileName().toString().replaceAll("(?i)\\.xml$", "");
        return sibling(xml, base + ".zip");
    }

    private static Path sibling(Path p, String name) {
        File[] here = p.toAbsolutePath().getParent().toFile().listFiles((d, n) -> n.equalsIgnoreCase(name));
        return here == null || here.length == 0 ? null : here[0].toPath();
    }

    private static String one(Path in, String form, String version, String token, String pin, String certificate,
                              boolean validateOnly, Path pdf, Path err, Path wrn, Path okFile) throws Exception {
        return one(in, form, version, token, pin, certificate, validateOnly, pdf, err, wrn, okFile, false);
    }

    /**
     * One declaration: name.pdf (or the signed one), name.wrn.txt with warnings, or name.err.txt; with statusFile also
     * name.ok.txt when the PDF was written (the watched folder's "done" marker). "ok", "warned", "refused" or "card"
     * (signing failed: the PIN or the card).
     */
    static String one(Path in, String form, String version, String token, String pin, String certificate,
                      boolean validateOnly, Path pdf, Path err, Path wrn, Path okFile, boolean statusFile) throws Exception {
        String xml;
        try (InputStream s = Uploads.xml(new ByteArrayInputStream(Files.readAllBytes(in)))) {
            xml = new String(s.readAllBytes(), StandardCharsets.UTF_8);
        }
        Path zip = in.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml") ? attachment(in) : null;
        FormsWebService.Prepared p = FormsWebService.prepare(form, version, xml, !validateOnly, zip == null ? null : zip.toFile(), null);
        if (p.error != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"message\":\"((?:[^\"\\\\]|\\\\.)*)\"")
                    .matcher(String.valueOf(p.error.entity));
            write(err, -9, m.find() ? m.group(1).replace("\\n", "\n").replace("\\\"", "\"") : String.valueOf(p.error.entity), in);
            return "refused";
        }
        Result r = p.chosen.result;
        String about = p.chosen.version.form + " " + p.chosen.version.id;
        try {
            if (r.resultCode < 0 || (!validateOnly && !r.hasPdf())) {
                write(err, r.resultCode, about + "\n" + r.message, in);
                return "refused";
            }
            if (r.resultCode > 0) write(wrn, r.resultCode, about + "\n" + r.message, in);
            if (validateOnly) {
                if (r.resultCode == 0) Files.writeString(okFile, about + "\n" + r.message, StandardCharsets.UTF_8);
                return r.resultCode > 0 ? "warned" : "ok";
            }
            byte[] bytes;
            if (token != null) {
                String signed = (r.folder.endsWith("/") || r.folder.endsWith(File.separator) ? r.folder : r.folder + "/") + "semnat.pdf";
                JsonObject o = new JsonObject();
                Response failed = SignWebService.sign(r.pdfPath, signed, pin, token, certificate, o);
                if (failed != null) {
                    write(err, -200, about + "\n" + o.optString("message"), in);
                    return "card";
                }
                bytes = SignWebService.read(signed);
            } else {
                bytes = r.pdf();
            }
            Files.write(pdf, bytes);
            if (statusFile) {
                Files.writeString(okFile, "Fisier: " + in + "\nPDF: " + pdf.getFileName() + (token != null ? " (semnat cu cardul " + token + ")" : " (nesemnat)")
                        + "\nCod: " + r.resultCode + "\n" + about + "\n" + r.message + (r.message.endsWith("\n") ? "" : "\n")
                        + "\nStergeti acest fisier ca declaratia sa fie prelucrata din nou.\n", StandardCharsets.UTF_8);
            }
            return r.resultCode > 0 ? "warned" : "ok";
        } finally {
            r.cleanup();
        }
    }

    private static boolean newer(Path result, long than) throws IOException {
        return Files.exists(result) && Files.getLastModifiedTime(result).toMillis() >= than;
    }

    private static void write(Path file, int code, String message, Path in) throws IOException {
        Files.writeString(file, "Fisier: " + in + "\nCod: " + code + "\n" + message + (message.endsWith("\n") ? "" : "\n"),
                StandardCharsets.UTF_8);
    }

    private static String pin() throws IOException {
        String pin = System.getenv("ANAF_PIN");
        String file = System.getenv("ANAF_PIN_FILE");
        if ((pin == null || pin.isEmpty()) && file != null && !file.isEmpty()) {
            if (!Files.isRegularFile(Path.of(file))) {
                System.err.println("ANAF_PIN_FILE nu exista: " + file);
                System.exit(2);
            }
            pin = Files.readString(Path.of(file)).trim();
        }
        if (pin == null || pin.isEmpty()) {
            System.err.println("Semnarea cere PIN-ul in ANAF_PIN sau intr-un fisier numit de ANAF_PIN_FILE");
            System.exit(2);
        }
        return pin;
    }

    private static void usage() {
        System.err.println("""
                bin/api batch <folder> [--recursive] [--out <folder>] [--form D300] [--version D300_27]
                                       [--sign <card>] [--certificate <alias|serie|subiect>] [--force] [--validate-only]
                Lasa langa fiecare declaratie: nume.pdf (nume-semnat.pdf cu --sign), nume.wrn.txt (atentionari)
                sau nume.err.txt (erori). PIN-ul cardului: ANAF_PIN sau ANAF_PIN_FILE.""");
    }
}
