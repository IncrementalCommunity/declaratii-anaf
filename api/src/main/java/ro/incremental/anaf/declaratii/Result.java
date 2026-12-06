package ro.incremental.anaf.declaratii;

import dec.Validation;
import pdf.PdfCreation;
import ro.incremental.anaf.memio.MemIO;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * One validation (and PDF) of one declaration.
 *
 * ANAF's validators and PDF creators work with file paths. When the version allows it (see FormRegistry.Loaded
 * #inMemory) those paths are in memory (memio): the XML, the error report and the PDF never reach the disk. Otherwise
 * each request gets its own private folder under the work folder (ANAF_WORKDIR, else the system temp folder).
 * Either way cleanup() drops everything; nothing is kept after the answer is sent.
 *
 * Created by Alex Proca <alex.proca@gmail.com> on 14/04/16.
 */
public class Result {
    public final String message;
    public final String decName;
    public final int resultCode;
    /** true when this request's files were only in memory */
    public final boolean inMemory;
    /** the PDF's path (in memory or on disk), or null when no PDF was made */
    public final String pdfPath;
    /** the request's folder (in memory or on disk), or null */
    public final String folder;

    private static final int PERIOADA_RAPORTARE_ERONATA = -4;
    private static final int FISIER_VALID = 0;
    private static final int TIP_DECLARATIE_NECUNOSCUT = -8;

    public static final int UNKNOWN_ERROR = -9;

    public Result(String message, int resultCode) {
        this(message, resultCode, "", false, null, null);
    }

    private Result(String message, int resultCode, String decName, boolean inMemory, String pdfPath, String folder) {
        this.message = message;
        this.resultCode = resultCode;
        this.decName = decName;
        this.inMemory = inMemory;
        this.pdfPath = pdfPath;
        this.folder = folder;
    }

    public boolean hasPdf() {
        if (pdfPath == null) return false;
        return inMemory ? MemIO.get(pdfPath) != null : new File(pdfPath).isFile();
    }

    public byte[] pdf() throws IOException {
        if (pdfPath == null) return null;
        return inMemory ? MemIO.get(pdfPath) : Files.readAllBytes(Path.of(pdfPath));
    }

    /** Drops everything this request wrote, in memory or on disk. */
    public void cleanup() {
        if (folder == null) return;
        if (inMemory) {
            MemIO.release(folder);
            return;
        }
        try (Stream<Path> files = Files.walk(Path.of(folder))) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // already gone
        }
    }

    /** The folder for per-request files on disk: ANAF_WORKDIR (for example a RAM disk or tmpfs), else the system temp folder. */
    static Path workDir() throws IOException {
        String env = System.getenv("ANAF_WORKDIR");
        Path dir = env == null || env.isBlank() ? Path.of(System.getProperty("java.io.tmpdir")) : Path.of(env.trim());
        Files.createDirectories(dir);
        return dir;
    }

    /** A new folder only this process can read, inside the work folder. */
    static File newFolder() throws IOException {
        try {
            return Files.createTempDirectory(workDir(), "anaf", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))).toFile();
        } catch (UnsupportedOperationException e) {
            return Files.createTempDirectory(workDir(), "anaf").toFile();
        }
    }

    public JsonObject toJsonObject() {
        JsonObject ret = new JsonObject();
        ret.put("message", message);
        ret.put("decName", decName);
        ret.put("resultCode", resultCode);
        return ret;
    }

    public String toJSON() {
        return toJsonObject().toString();
    }

    @Override
    public String toString() {
        return "Result{Message=" + message + ", DecName=" + decName + ", ResultCode=" + resultCode + ", inMemory=" + inMemory + "}";
    }

    /** With the current manifest's version of the form (d300). createPdf=false only validates. */
    public static Result current(String xml, String declName, boolean createPdf) {
        FormRegistry registry = FormRegistry.get();
        FormRegistry.Version v = registry.find(declName, "latest");
        if (v == null) return new Result("Tip declaratie necunoscut \"" + declName + "\"", TIP_DECLARATIE_NECUNOSCUT);
        try {
            FormRegistry.Loaded loaded = registry.load(v);
            return fromXml(xml, declName.toLowerCase(Locale.ROOT), loaded.newValidator(),
                    createPdf ? loaded.newPdfCreator() : null, null, loaded.inMemory());
        } catch (ReflectiveOperationException | RuntimeException e) {
            return new Result(e.toString(), UNKNOWN_ERROR);
        }
    }

    /**
     * Validates the XML and, unless it has errors and a creator is given, makes the PDF. zipFile (a file on disk, or
     * null) is attached to the PDF. inMemory: the version's code was rewritten to memio, so its files can be in
     * memory. Call cleanup() when done.
     */
    public static Result fromXml(String xml, String declName, Validation validator, PdfCreation pdfCreation, String zipFile,
                                 boolean inMemory) {
        String folder = null;
        try {
            byte[] xmlBytes = xml.getBytes(StandardCharsets.UTF_8);
            String zip = zipFile == null ? "" : zipFile;
            if (inMemory) {
                folder = MemIO.newRoot();
                MemIO.put(folder + declName + ".xml", xmlBytes);
                if (zipFile != null) {
                    zip = folder + new File(zipFile).getName();
                    MemIO.put(zip, Files.readAllBytes(Path.of(zipFile)));
                }
            } else {
                folder = newFolder().getAbsolutePath() + File.separator;
                Files.write(Path.of(folder + declName + ".xml"), xmlBytes);
            }
            return run(validator, pdfCreation, folder + declName + ".xml", declName, zip, folder, inMemory);
        } catch (Throwable e) {
            e.printStackTrace();
            return new Result(String.valueOf(e.getMessage()), UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    /**
     * One validation or PDF at a time: ANAF's validators and its shared DecValidation/DecPdf keep state in static
     * fields, which concurrent requests could mix up (reported by a fork of this project). Fair, so requests run in
     * the order they came; a request that waits longer than ANAF_LOCK_TIMEOUT seconds (default 120) is refused.
     */
    private static final java.util.concurrent.locks.ReentrantLock ANAF = new java.util.concurrent.locks.ReentrantLock(true);
    private static final long LOCK_TIMEOUT_SECONDS = longEnv("ANAF_LOCK_TIMEOUT", 120);

    private static long longEnv(String name, long fallback) {
        try {
            return Long.parseLong(System.getenv(name));
        } catch (Exception e) {
            return fallback;
        }
    }

    /** Runs other ANAF code (DUKIntegrator's PDF check) under the same one-at-a-time rule. */
    static <T> T withAnafLock(java.util.concurrent.Callable<T> work) throws Exception {
        if (!ANAF.tryLock(LOCK_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)) {
            throw new IllegalStateException("Serviciul este ocupat cu alte declaratii; reincercati in cateva minute");
        }
        try {
            return work.call();
        } finally {
            ANAF.unlock();
        }
    }

    private static Result run(Validation validator, PdfCreation pdfCreation, String xmlPath, String declName,
                              String zip, String folder, boolean inMemory) {
        boolean locked = false;
        try {
            locked = ANAF.tryLock(LOCK_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS);
            if (!locked) {
                return new Result("Serviciul este ocupat cu alte declaratii; reincercati in cateva minute", UNKNOWN_ERROR,
                        declName, inMemory, null, folder);
            }
            return runLocked(validator, pdfCreation, xmlPath, declName, zip, folder, inMemory);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result("Validarea a fost intrerupta", UNKNOWN_ERROR, declName, inMemory, null, folder);
        } finally {
            if (locked) ANAF.unlock();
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
                case PERIOADA_RAPORTARE_ERONATA:
                    finalMessage += "Perioada raportare eronata \"" + declName + "\" " + newLine;
                    break;
                case TIP_DECLARATIE_NECUNOSCUT:
                    finalMessage += "Tip declaratie necunoscut \"" + declName + "\" " + newLine;
                    break;
                case FISIER_VALID:
                    finalMessage += "Validare fara erori " + newLine;
                    break;
                default:
                    String errors = readText(errPath, inMemory);
                    if (returnCode > FISIER_VALID) {
                        finalMessage += "Atentionari la validare fisier " + newLine + errors;
                        break;
                    }
                    if (returnCode > PERIOADA_RAPORTARE_ERONATA) {
                        finalMessage += "Erori la validare fisier " + newLine + errors;
                        break;
                    }
                    finalMessage += "Erori la validare fisier; cod eroare=" + returnCode + newLine;
                    break;
            }

            if (returnCode >= FISIER_VALID && pdfCreation != null) {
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
            return new Result(String.valueOf(e.getMessage()), UNKNOWN_ERROR, declName, inMemory, null, folder);
        }
    }

    /** The validator's error report, one line per finding, each ending in a line break. */
    private static String readText(String path, boolean inMemory) throws IOException {
        byte[] bytes = inMemory ? MemIO.get(path) : (new File(path).isFile() ? Files.readAllBytes(Path.of(path)) : null);
        if (bytes == null || bytes.length == 0) return "";
        StringBuilder out = new StringBuilder();
        for (String line : new String(bytes, StandardCharsets.UTF_8).split("\\r?\\n", -1)) {
            out.append(line).append(System.lineSeparator());
        }
        // split leaves one empty piece after a final line break
        String s = out.toString();
        return s.endsWith(System.lineSeparator() + System.lineSeparator()) ? s.substring(0, s.length() - System.lineSeparator().length()) : s;
    }
}
