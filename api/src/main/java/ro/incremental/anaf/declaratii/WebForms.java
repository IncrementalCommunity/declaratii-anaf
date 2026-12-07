package ro.incremental.anaf.declaratii;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Web forms for natural persons (/formular): a page asks the questions, POST /formular/{c168|d212} builds the XML
 * with the same code as the MCP tools, has ANAF's validator check it and answers with the PDF to upload to SPV.
 * Our own forms, not a copy of ANAF's web application: they only produce the same XML and PDF.
 */
final class WebForms {

    private static final String PAGE = page();

    private WebForms() {
    }

    private static String page() {
        try (InputStream in = WebForms.class.getResourceAsStream("/formular.html")) {
            return in == null ? "<!DOCTYPE html><p>formular.html lipseste" : new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "<!DOCTYPE html><p>" + e.getMessage();
        }
    }

    static Response page(Request r) {
        return Response.ok(PAGE, MediaType.TEXT_HTML + ";charset=utf-8").build();
    }

    /** Multipart: "data" (the answers as JSON, the MCP tool's arguments) and, for C168, one or more "contract" files. */
    static Response create(Request r, String form) throws IOException {
        String json = r.field("data");
        if (json == null || json.isBlank()) return FormsWebService.error(400, "Lipsesc datele formularului (campul data)");
        Object parsed = JsonParser.parse(json);
        if (!(parsed instanceof JsonObject args)) return FormsWebService.error(400, "Datele formularului nu sunt un obiect JSON");
        McpServer.Built built;
        File zip = null;
        try {
            switch (form.toLowerCase(Locale.ROOT)) {
                case "c168" -> {
                    built = McpServer.c168(args);
                    zip = contractZip(r);
                    if (zip == null) return FormsWebService.error(400, "Atasati contractul de inchiriere (PDF sau imagine scanata)");
                }
                case "d212" -> built = McpServer.d212Rent(args);
                default -> {
                    return FormsWebService.error(404, "Formular web necunoscut: " + form);
                }
            }
            FormsWebService.Prepared p = FormsWebService.prepare(form.toUpperCase(Locale.ROOT), null, built.xml(), true, zip, null);
            if (p.error != null) return p.error;
            try {
                Result res = p.chosen.result;
                if (!res.hasPdf()) {
                    JsonObject o = new JsonObject();
                    o.put("resultCode", res.resultCode);
                    o.put("message", res.message);
                    o.put("xml", built.xml());
                    return FormsWebService.json(422, o);
                }
                Response.Builder b = Response.ok(res.pdf(), "application/pdf")
                        .header("Content-Disposition", "attachment; filename=\"" + built.fileName() + "\"")
                        .header("X-Result-Code", res.resultCode);
                // what to check and how the sums were worked out, for the page to show (ASCII, URL-encoded)
                String notes = String.join("\n", built.warnings()) + built.notes();
                if (!notes.isBlank()) b.header("X-Notes", java.net.URLEncoder.encode(notes.trim(), StandardCharsets.UTF_8));
                return b.build();
            } finally {
                p.chosen.result.cleanup();
            }
        } catch (IllegalArgumentException e) {
            return FormsWebService.error(400, e.getMessage());
        } finally {
            FormsWebService.deleteTemp(zip);
        }
    }

    /** The uploaded contract: a ZIP as is, else the file(s) put into contract.zip. Null when nothing was sent. */
    private static File contractZip(Request r) throws IOException {
        List<Multipart.Part> files = r.files("contract");
        if (files.isEmpty()) return null;
        if (files.size() == 1 && files.get(0).fileName() != null && files.get(0).fileName().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            return FormsWebService.saveTemp(new Request.Upload(files.get(0).bytes(), files.get(0).fileName()), ".zip");
        }
        Path dir = Files.createTempDirectory(Result.workDir(), "anaf");
        File zip = dir.resolve("contract.zip").toFile();
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            int i = 1;
            for (Multipart.Part f : files) {
                String name = f.fileName() == null || f.fileName().isBlank() ? "contract-" + i : new File(f.fileName().replace('\\', '/')).getName();
                z.putNextEntry(new ZipEntry(name.replaceAll("[^A-Za-z0-9._ -]", "_")));
                z.write(f.bytes());
                z.closeEntry();
                i++;
            }
        }
        return zip;
    }
}
