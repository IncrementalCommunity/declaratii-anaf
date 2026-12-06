package ro.incremental.anaf.declaratii;

import dec.Validation;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.json.JSONArray;
import org.json.JSONObject;
import pdf.PdfCreation;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Every version of each ANAF form's validator and PDF creator, and every file of the ANAF mirror.
 *
 *   GET  /forms                                   forms, their current version and how many versions are kept
 *   GET  /forms/{form}/versions                   every version, oldest first
 *   POST /forms/{form}/validate?version=latest    validate an XML (multipart "file", or the XML as the body)
 *   POST /forms/{form}/pdf?version=latest         validate and return the PDF
 *   GET  /anaf/{path}                             a mirrored file, at its static.anaf.ro path
 *   GET  /health                                  mirror summary
 */
@Path("/")
public class FormsWebService {

    @GET
    @Path("/health")
    @Produces(MediaType.APPLICATION_JSON)
    public Response health() {
        return json(200, FormRegistry.get().summary());
    }

    @GET
    @Path("/forms")
    @Produces(MediaType.APPLICATION_JSON)
    public Response forms() {
        FormRegistry registry = FormRegistry.get();
        JSONArray out = new JSONArray();
        for (String form : registry.forms()) {
            List<FormRegistry.Version> versions = registry.versions(form);
            FormRegistry.Version current = registry.find(form, "latest");
            JSONObject o = new JSONObject();
            o.put("form", form);
            o.put("versions", versions.size());
            o.put("latest", current.id);
            o.put("inCurrentManifest", current.current);
            out.put(o);
        }
        return Response.ok(out.toString(), MediaType.APPLICATION_JSON).build();
    }

    @GET
    @Path("/forms/{form}/versions")
    @Produces(MediaType.APPLICATION_JSON)
    public Response versions(@PathParam("form") String form) {
        List<FormRegistry.Version> versions = FormRegistry.get().versions(form);
        if (versions.isEmpty()) return error(404, "Formular necunoscut: " + form);
        JSONArray out = new JSONArray();
        for (FormRegistry.Version v : versions) out.put(v.toJSON());
        return Response.ok(out.toString(), MediaType.APPLICATION_JSON).build();
    }

    @POST
    @Path("/forms/{form}/validate")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response validateUpload(@PathParam("form") String form, @QueryParam("version") String version,
                                   @FormDataParam("file") InputStream file) {
        return run(form, version, file, false);
    }

    @POST
    @Path("/forms/{form}/validate")
    @Consumes({MediaType.APPLICATION_XML, MediaType.TEXT_XML, MediaType.TEXT_PLAIN, MediaType.APPLICATION_OCTET_STREAM})
    @Produces(MediaType.APPLICATION_JSON)
    public Response validateBody(@PathParam("form") String form, @QueryParam("version") String version, InputStream body) {
        return run(form, version, body, false);
    }

    @POST
    @Path("/forms/{form}/pdf")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces({"application/pdf", MediaType.APPLICATION_JSON})
    public Response pdfUpload(@PathParam("form") String form, @QueryParam("version") String version,
                              @FormDataParam("file") InputStream file) {
        return run(form, version, file, true);
    }

    @POST
    @Path("/forms/{form}/pdf")
    @Consumes({MediaType.APPLICATION_XML, MediaType.TEXT_XML, MediaType.TEXT_PLAIN, MediaType.APPLICATION_OCTET_STREAM})
    @Produces({"application/pdf", MediaType.APPLICATION_JSON})
    public Response pdfBody(@PathParam("form") String form, @QueryParam("version") String version, InputStream body) {
        return run(form, version, body, true);
    }

    @GET
    @Path("/anaf/{path: .+}")
    public Response file(@PathParam("path") String path) {
        File f = FormRegistry.get().file(path);
        if (f == null) return error(404, "Fisierul nu este in oglinda ANAF: " + path);
        String type = URLConnection.guessContentTypeFromName(f.getName());
        if (f.getName().toLowerCase(Locale.ROOT).endsWith(".xsd")) type = "application/xml";
        if (type == null) type = MediaType.APPLICATION_OCTET_STREAM;
        Response.ResponseBuilder r = Response.ok(f, type)
                .header("Content-Disposition", "inline; filename=\"" + f.getName() + "\"");
        JSONObject entry = FormRegistry.get().entry(path);
        if (entry != null && entry.has("sha256")) r.header("X-Sha256", entry.getString("sha256"));
        if (entry != null && entry.has("lastModified")) r.header("Last-Modified", entry.getString("lastModified"));
        return r.build();
    }

    // ------------------------------------------------------------------

    private Response run(String form, String version, InputStream xml, boolean wantPdf) {
        if (xml == null) return error(400, "Lipseste fisierul XML");
        FormRegistry registry = FormRegistry.get();
        FormRegistry.Version v = registry.find(form, version);
        if (v == null) {
            return registry.versions(form).isEmpty()
                    ? error(404, "Formular necunoscut: " + form)
                    : error(404, "Versiune necunoscuta pentru " + form.toUpperCase(Locale.ROOT) + ": " + version);
        }
        if (wantPdf && v.pdfJar == null) return error(404, "Versiunea " + v.id + " nu are generator PDF in oglinda");

        Result result;
        String validatorVersion = null, pdfVersion = null;
        try {
            FormRegistry.Loaded loaded = registry.load(v);
            Validation validator = loaded.newValidator();
            PdfCreation creator = wantPdf ? loaded.newPdfCreator() : null;
            try { validatorVersion = validator.getLastVersion(); } catch (Throwable ignored) { }
            try { if (creator != null) pdfVersion = creator.getLastVersion(); } catch (Throwable ignored) { }
            result = Result.fromXml(read(xml), v.form.toLowerCase(Locale.ROOT), validator, creator);
        } catch (Throwable e) {
            e.printStackTrace();
            result = new Result(e.getClass().getSimpleName() + ": " + e.getMessage(), Result.UNKNOWN_ERROR);
        }

        try {
            JSONObject out = new JSONObject();
            out.put("form", v.form);
            out.put("version", v.id);
            if (validatorVersion != null) out.put("validatorVersion", validatorVersion);
            if (pdfVersion != null) out.put("pdfVersion", pdfVersion);
            out.put("resultCode", result.resultCode);
            out.put("message", result.message);

            if (wantPdf && result.pdfFile != null && result.pdfFile.isFile()) {
                byte[] pdf = java.nio.file.Files.readAllBytes(result.pdfFile.toPath());
                return Response.ok(pdf, "application/pdf")
                        .header("Content-Disposition", "attachment; filename=\"" + v.form.toLowerCase(Locale.ROOT) + ".pdf\"")
                        .header("X-Form-Version", v.id)
                        .header("X-Result-Code", result.resultCode)
                        .build();
            }
            return json(wantPdf ? 422 : 200, out);
        } catch (IOException e) {
            return error(500, e.getMessage());
        } finally {
            result.cleanup();
        }
    }

    private static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static Response json(int status, JSONObject body) {
        return Response.status(status).entity(body.toString()).type(MediaType.APPLICATION_JSON).build();
    }

    private static Response error(int status, String message) {
        JSONObject o = new JSONObject();
        o.put("resultCode", Result.UNKNOWN_ERROR);
        o.put("message", message);
        return json(status, o);
    }
}
