package ro.incremental.anaf.declaratii;

import dec.Validation;
import org.json.JSONObject;
import pdf.PdfCreation;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * One validation (and PDF) of one declaration. ANAF's validators and PDF creators read and write files, so each
 * request gets its own private folder under the work folder (ANAF_WORKDIR, else the system temp folder); cleanup()
 * deletes it. Nothing is kept after the answer is sent.
 *
 * Created by Alex Proca <alex.proca@gmail.com> on 14/04/16.
 */
@SuppressWarnings("unchecked")
public class Result {
    public final String message;
    public final String decName;
    public final File pdfFile;
    public final File xmlFile;
    public final File errFile;
    public final int resultCode;
    private final File folder;

    private static final int PERIOADA_RAPORTARE_ERONATA = -4;
    private static final int FISIER_VALID = 0;
    private static final int TIP_DECLARATIE_NECUNOSCUT = -8;

    public static final int UNKNOWN_ERROR = -9;

    // The current manifest's validators and PDF creators, by form (d300), from packages.txt.
    private static final Map<String, Class<PdfCreation>> creators = new HashMap<>();
    private static final Map<String, Class<Validation>> validators = new HashMap<>();

    static {
        InputStream packages = Thread.currentThread().getContextClassLoader().getResourceAsStream("packages.txt");
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(packages, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try {
                    creators.put(line, (Class<PdfCreation>) Class.forName(line + ".PdfCreator"));
                    validators.put(line, (Class<Validation>) Class.forName(line + "validator.Validator"));
                } catch (ClassNotFoundException e) {
                    System.err.println("packages.txt: no validator or PDF creator for " + line);
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public Result(String message, int resultCode) {
        this(message, resultCode, null, null, null, "", null);
    }

    private Result(String message, int resultCode, File pdfFile, File xmlFile, File errFile, String decName, File folder) {
        this.message = message;
        this.resultCode = resultCode;
        this.pdfFile = pdfFile;
        this.xmlFile = xmlFile;
        this.errFile = errFile;
        this.decName = decName;
        this.folder = folder;
    }

    private Result withMessage(String message, int resultCode) {
        return new Result(message, resultCode, null, xmlFile, errFile, decName, folder);
    }

    /** Deletes everything this request wrote. */
    public void cleanup() {
        if (folder == null) return;
        try (Stream<Path> files = Files.walk(folder.toPath())) {
            files.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // already gone
        }
    }

    /** The folder for per-request files: ANAF_WORKDIR (for example a RAM disk or tmpfs), else the system temp folder. */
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

    public JSONObject toJSONObject() {
        JSONObject ret = new JSONObject();
        ret.put("message", message);
        ret.put("decName", decName);
        ret.put("resultCode", resultCode);
        return ret;
    }

    public String toJSON() {
        return toJSONObject().toString();
    }

    @Override
    public String toString() {
        return "Result{Message=" + message + ", DecName=" + decName + ", ResultCode=" + resultCode + "}";
    }

    /** With the current manifest's version of the form (d300). createPdf=false only validates. */
    public static Result current(String xml, String declName, boolean createPdf) {
        Class<Validation> v = validators.get(declName);
        Class<PdfCreation> p = creators.get(declName);
        if (v == null || p == null) {
            return new Result("Tip declaratie necunoscut \"" + declName + "\"", TIP_DECLARATIE_NECUNOSCUT);
        }
        try {
            return fromXml(xml, declName, v.getDeclaredConstructor().newInstance(),
                    createPdf ? p.getDeclaredConstructor().newInstance() : null, null);
        } catch (ReflectiveOperationException e) {
            return new Result(e.toString(), UNKNOWN_ERROR);
        }
    }

    public static Result fromXml(String xml, String declName, Validation validator, PdfCreation pdfCreation) {
        return fromXml(xml, declName, validator, pdfCreation, null);
    }

    /**
     * Writes the XML into a new private folder, validates it and, unless it has errors and a creator is given, makes
     * the PDF there. zipFile: a ZIP to attach to the PDF (some forms take one), or null. Call cleanup() when done.
     */
    public static Result fromXml(String xml, String declName, Validation validator, PdfCreation pdfCreation, String zipFile) {
        File folder = null;
        try {
            folder = newFolder();
            File xmlFile = new File(folder, declName + ".xml");
            Files.writeString(xmlFile.toPath(), xml, StandardCharsets.UTF_8);
            return validateAndCreatePdf(validator, pdfCreation, xmlFile, declName, zipFile, folder);
        } catch (Throwable e) {
            e.printStackTrace();
            Result r = new Result(String.valueOf(e.getMessage()), UNKNOWN_ERROR, null, null, null, declName, folder);
            return r;
        }
    }

    private static Result validateAndCreatePdf(Validation validator, PdfCreation pdfCreation, File xml, String declName,
                                               String zipFile, File folder) {
        String xmlFilePath = xml.getAbsolutePath();
        File errFile = new File(xmlFilePath + ".err.txt");
        File pdfFile = new File(xmlFilePath + ".pdf");
        Result base = new Result("", UNKNOWN_ERROR, null, xml, errFile, declName, folder);
        try {
            String finalMessage = "";
            String newLine = System.lineSeparator();

            int returnCode = validator.parseDocument(xmlFilePath, errFile.getAbsolutePath());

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
                    StringBuilder errorBuffer = new StringBuilder();
                    if (errFile.exists()) {
                        try (BufferedReader reader = Files.newBufferedReader(errFile.toPath(), StandardCharsets.UTF_8)) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                errorBuffer.append(line).append(newLine);
                            }
                        }
                    }
                    if (returnCode > FISIER_VALID) {
                        finalMessage += "Atentionari la validare fisier " + newLine + errorBuffer;
                        break;
                    }
                    if (returnCode > PERIOADA_RAPORTARE_ERONATA) {
                        finalMessage += "Erori la validare fisier " + newLine + errorBuffer;
                        break;
                    }
                    finalMessage += "Erori la validare fisier; cod eroare=" + returnCode + newLine;
                    break;
            }

            if (returnCode >= FISIER_VALID && pdfCreation != null) {
                String pdfError = pdfCreation.createPdf(validator.getInfo(), pdfFile.getAbsolutePath(), xmlFilePath,
                        zipFile == null ? "" : zipFile);
                if (pdfError != null && !pdfError.isEmpty()) {
                    finalMessage += "Eroare la crearea PDF: " + pdfError + newLine;
                    return base.withMessage(finalMessage, returnCode);
                }
                return new Result(finalMessage, returnCode, pdfFile, xml, errFile, declName, folder);
            }
            return base.withMessage(finalMessage, returnCode);
        } catch (Throwable e) {
            e.printStackTrace();
            return base.withMessage(String.valueOf(e.getMessage()), UNKNOWN_ERROR);
        }
    }
}
