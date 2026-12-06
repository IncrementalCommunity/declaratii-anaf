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
 *   POST /forms/validate?form=&version=           validate an XML (multipart "file", or the XML as the body)
 *   POST /forms/pdf?form=&version=                validate and return the PDF
 *   POST /forms/{form}/validate?version=          the same with the form in the path
 *   POST /forms/{form}/pdf?version=
 *
 * With no form, the form is read from the XML (FormDetector). With no version, the versions are tried from the
 * current manifest's, then newest to oldest, and the first that accepts the file's period is used: a validator
 * that answers -4 (perioada raportare eronata) or -8 (tip declaratie necunoscut), or fails, is passed over.
 * version=latest forces the current manifest's version.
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
    @Path("/forms/validate")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces(MediaType.APPLICATION_JSON)
    public Response validateUploadDetect(@QueryParam("form") String form, @QueryParam("version") String version,
                                         @FormDataParam("file") InputStream file) {
        return run(form, version, file, false);
    }

    @POST
    @Path("/forms/validate")
    @Consumes({MediaType.APPLICATION_XML, MediaType.TEXT_XML, MediaType.TEXT_PLAIN, MediaType.APPLICATION_OCTET_STREAM})
    @Produces(MediaType.APPLICATION_JSON)
    public Response validateBodyDetect(@QueryParam("form") String form, @QueryParam("version") String version, InputStream body) {
        return run(form, version, body, false);
    }

    @POST
    @Path("/forms/pdf")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces({"application/pdf", MediaType.APPLICATION_JSON})
    public Response pdfUploadDetect(@QueryParam("form") String form, @QueryParam("version") String version,
                                    @FormDataParam("file") InputStream file) {
        return run(form, version, file, true);
    }

    @POST
    @Path("/forms/pdf")
    @Consumes({MediaType.APPLICATION_XML, MediaType.TEXT_XML, MediaType.TEXT_PLAIN, MediaType.APPLICATION_OCTET_STREAM})
    @Produces({"application/pdf", MediaType.APPLICATION_JSON})
    public Response pdfBodyDetect(@QueryParam("form") String form, @QueryParam("version") String version, InputStream body) {
        return run(form, version, body, true);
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

    /** How many versions are tried at most when none is given (ANAF_AUTODETECT_MAX, default 60). */
    private static final int AUTODETECT_MAX = intEnv("ANAF_AUTODETECT_MAX", 60);

    private static final int PERIOADA_RAPORTARE_ERONATA = -4;
    private static final int TIP_DECLARATIE_NECUNOSCUT = -8;

    private Response run(String formParam, String versionParam, InputStream in, boolean wantPdf) {
        if (in == null) return error(400, "Lipseste fisierul XML");
        String xml;
        try {
            xml = read(in);
        } catch (IOException e) {
            return error(400, "Fisierul XML nu poate fi citit: " + e.getMessage());
        }
        FormRegistry registry = FormRegistry.get();

        // 1. The form: as given, else read from the XML.
        JSONObject detected = new JSONObject();
        String form = blank(formParam) ? null : formParam.trim();
        if (form == null) {
            FormDetector.Detection d = FormDetector.detect(xml, registry.forms());
            if (d.namespace != null) detected.put("namespace", d.namespace);
            if (d.root != null) detected.put("root", d.root);
            if (d.form == null) {
                JSONObject o = new JSONObject();
                o.put("resultCode", Result.UNKNOWN_ERROR);
                o.put("message", "Nu am recunoscut declaratia din XML; trimiteti parametrul form");
                o.put("detected", detected);
                return json(422, o);
            }
            form = d.form;
            detected.put("form", d.form);
            detected.put("by", d.by);
        } else {
            detected.put("form", form.toUpperCase(Locale.ROOT));
            detected.put("by", "parameter");
        }
        if (registry.versions(form).isEmpty()) return error(404, "Formular necunoscut: " + form);

        // 2. The version: as given, else the first that accepts the file.
        List<FormRegistry.Version> candidates;
        boolean auto = blank(versionParam);
        if (auto) {
            candidates = registry.candidates(form);
            if (candidates.size() > AUTODETECT_MAX) candidates = candidates.subList(0, AUTODETECT_MAX);
        } else {
            FormRegistry.Version v = registry.find(form, versionParam.trim());
            if (v == null) return error(404, "Versiune necunoscuta pentru " + form.toUpperCase(Locale.ROOT) + ": " + versionParam);
            candidates = java.util.Collections.singletonList(v);
        }
        if (wantPdf && !auto && candidates.get(0).pdfJar == null) {
            return error(404, "Versiunea " + candidates.get(0).id + " nu are generator PDF in oglinda");
        }

        JSONArray tried = new JSONArray();
        Attempt chosen = null, first = null;
        for (FormRegistry.Version v : candidates) {
            Attempt a = attempt(registry, v, xml, wantPdf, auto);
            JSONObject t = new JSONObject();
            t.put("version", v.id);
            t.put("resultCode", a.result.resultCode);
            if (a.validatorVersion != null) t.put("validatorVersion", a.validatorVersion);
            tried.put(t);
            if (first == null) first = a;
            if (!auto || accepts(a)) {
                chosen = a;
                break;
            }
            if (a != first) a.result.cleanup();
        }
        boolean accepted = chosen != null;
        if (chosen == null) chosen = first;
        else if (first != chosen) first.result.cleanup();

        try {
            JSONObject out = new JSONObject();
            out.put("form", chosen.version.form);
            out.put("version", chosen.version.id);
            if (chosen.validatorVersion != null) out.put("validatorVersion", chosen.validatorVersion);
            if (chosen.pdfVersion != null) out.put("pdfVersion", chosen.pdfVersion);
            out.put("resultCode", chosen.result.resultCode);
            out.put("message", chosen.result.message);
            out.put("detected", detected);
            if (auto) {
                JSONObject ad = new JSONObject();
                ad.put("accepted", accepted);
                ad.put("tried", tried);
                if (!accepted) ad.put("note", "Nicio versiune nu a acceptat fisierul; rezultatul este al versiunii curente");
                out.put("autodetect", ad);
            }

            Result r = chosen.result;
            if (wantPdf && r.pdfFile != null && r.pdfFile.isFile()) {
                byte[] pdf = java.nio.file.Files.readAllBytes(r.pdfFile.toPath());
                return Response.ok(pdf, "application/pdf")
                        .header("Content-Disposition", "attachment; filename=\"" + chosen.version.form.toLowerCase(Locale.ROOT) + ".pdf\"")
                        .header("X-Form", chosen.version.form)
                        .header("X-Form-Version", chosen.version.id)
                        .header("X-Detected-By", detected.optString("by"))
                        .header("X-Result-Code", r.resultCode)
                        .build();
            }
            if (wantPdf && chosen.version.pdfJar == null && r.resultCode >= 0) {
                out.put("message", r.message + "Versiunea " + chosen.version.id + " nu are generator PDF in oglinda");
            }
            return json(wantPdf ? 422 : 200, out);
        } catch (IOException e) {
            return error(500, e.getMessage());
        } finally {
            chosen.result.cleanup();
        }
    }

    private static final class Attempt {
        FormRegistry.Version version;
        Result result;
        String validatorVersion, pdfVersion;
        boolean failed;
    }

    /** A version takes the file when it neither rejects its period or type nor fails to run. */
    private static boolean accepts(Attempt a) {
        int c = a.result.resultCode;
        return !a.failed && c > PERIOADA_RAPORTARE_ERONATA && c != TIP_DECLARATIE_NECUNOSCUT;
    }

    private static Attempt attempt(FormRegistry registry, FormRegistry.Version v, String xml, boolean wantPdf, boolean auto) {
        Attempt a = new Attempt();
        a.version = v;
        // While trying versions, a version is opened only for this request; the one used is kept open.
        FormRegistry.Loaded loaded = auto ? registry.open(v) : registry.load(v);
        try {
            Validation validator = loaded.newValidator();
            PdfCreation creator = wantPdf ? loaded.newPdfCreator() : null;
            try { a.validatorVersion = validator.getLastVersion(); } catch (Throwable ignored) { }
            try { if (creator != null) a.pdfVersion = creator.getLastVersion(); } catch (Throwable ignored) { }
            a.result = Result.fromXml(xml, v.form.toLowerCase(Locale.ROOT), validator, creator);
            a.failed = a.result.resultCode == Result.UNKNOWN_ERROR && a.result.pdfFile == null;
        } catch (Throwable e) {
            a.result = new Result(e.getClass().getSimpleName() + ": " + e.getMessage(), Result.UNKNOWN_ERROR);
            a.failed = true;
        } finally {
            if (auto) {
                if (accepts(a)) registry.load(v);   // keep the version that matched for the next request
                loaded.close();
            }
        }
        return a;
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static int intEnv(String name, int fallback) {
        try {
            return Integer.parseInt(System.getenv(name));
        } catch (Exception e) {
            return fallback;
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
