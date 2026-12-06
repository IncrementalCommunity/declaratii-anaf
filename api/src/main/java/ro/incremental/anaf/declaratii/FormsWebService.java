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
                                         @QueryParam("options") String options, @FormDataParam("file") InputStream file) {
        return run(form, version, file, false, null, options);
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
                                    @QueryParam("options") String options, @FormDataParam("file") InputStream file,
                                    @FormDataParam("zip") InputStream zip) {
        return run(form, version, file, true, zip, options);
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
                                   @QueryParam("options") String options, @FormDataParam("file") InputStream file) {
        return run(form, version, file, false, null, options);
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
                              @QueryParam("options") String options, @FormDataParam("file") InputStream file,
                              @FormDataParam("zip") InputStream zip) {
        return run(form, version, file, true, zip, options);
    }

    @POST
    @Path("/forms/{form}/pdf")
    @Consumes({MediaType.APPLICATION_XML, MediaType.TEXT_XML, MediaType.TEXT_PLAIN, MediaType.APPLICATION_OCTET_STREAM})
    @Produces({"application/pdf", MediaType.APPLICATION_JSON})
    public Response pdfBody(@PathParam("form") String form, @QueryParam("version") String version, InputStream body) {
        return run(form, version, body, true);
    }

    @GET
    @Path("/forms/{form}/documents")
    @Produces(MediaType.APPLICATION_JSON)
    public Response documents(@PathParam("form") String form) {
        if (FormRegistry.get().versions(form).isEmpty()) return error(404, "Formular necunoscut: " + form);
        return Response.ok(FormRegistry.get().documents(form).toString(), MediaType.APPLICATION_JSON).build();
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
        return run(formParam, versionParam, in, wantPdf, null, null);
    }

    private Response run(String formParam, String versionParam, InputStream in, boolean wantPdf, InputStream zip, String options) {
        if (in == null) return error(400, "Lipseste fisierul XML");
        java.io.File zipFile = null;
        try {
            String xml = read(in);
            zipFile = saveTemp(zip, ".zip");
            Prepared p = prepare(formParam, versionParam, xml, wantPdf, zipFile, options);
            if (p.error != null) return p.error;
            try {
                Result r = p.chosen.result;
                if (wantPdf && r.hasPdf()) {
                    byte[] pdf = r.pdf();
                    return pdfResponse(pdf, p, p.chosen.version.form.toLowerCase(Locale.ROOT) + ".pdf");
                }
                if (wantPdf && p.chosen.version.pdfJar == null && r.resultCode >= 0) {
                    p.out.put("message", r.message + "Versiunea " + p.chosen.version.id + " nu are generator PDF in oglinda");
                }
                return json(wantPdf ? 422 : 200, p.out);
            } finally {
                p.chosen.result.cleanup();
            }
        } catch (IOException e) {
            return error(400, "Fisierul nu poate fi citit: " + e.getMessage());
        } finally {
            if (zipFile != null) zipFile.delete();
        }
    }

    static Response pdfResponse(byte[] pdf, Prepared p, String fileName) {
        return Response.ok(pdf, "application/pdf")
                .header("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                .header("X-Form", p.chosen.version.form)
                .header("X-Form-Version", p.chosen.version.id)
                .header("X-Detected-By", p.out.optJSONObject("detected") == null ? "" : p.out.getJSONObject("detected").optString("by"))
                .header("X-Result-Code", p.chosen.result.resultCode)
                .header("X-Files", p.chosen.result.inMemory ? "memory" : "disk")
                .build();
    }

    /** The outcome of validating (and, with wantPdf, making the PDF of) one XML. */
    static final class Prepared {
        Response error;      // set when nothing could be run
        Attempt chosen;      // the version used; its result's files are the caller's to clean up
        JSONObject out;      // the JSON answer
    }

    /**
     * Picks the form (given, or read from the XML) and the version (given, or the first that accepts the file),
     * validates the XML and, with wantPdf, makes the PDF. zipFile (or null) is attached to the PDF; options is the
     * validator option mask (see GET /forms/{form}/options), or null for the validator's default.
     */
    static Prepared prepare(String formParam, String versionParam, String xml, boolean wantPdf, java.io.File zipFile, String options) {
        Prepared p = new Prepared();
        FormRegistry registry = FormRegistry.get();
        Long optionMask = null;
        if (!blank(options)) {
            try {
                optionMask = Long.parseLong(options.trim());
            } catch (NumberFormatException e) {
                p.error = error(400, "options trebuie sa fie un numar (vezi /forms/{form}/options)");
                return p;
            }
        }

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
                p.error = json(422, o);
                return p;
            }
            form = d.form;
            detected.put("form", d.form);
            detected.put("by", d.by);
        } else {
            detected.put("form", form.toUpperCase(Locale.ROOT));
            detected.put("by", "parameter");
        }
        if (registry.versions(form).isEmpty()) {
            p.error = error(404, "Formular necunoscut: " + form);
            return p;
        }

        // 2. The version: as given, else the first that accepts the file.
        List<FormRegistry.Version> candidates;
        boolean auto = blank(versionParam);
        if (auto) {
            candidates = registry.candidates(form);
            if (candidates.size() > AUTODETECT_MAX) candidates = candidates.subList(0, AUTODETECT_MAX);
        } else {
            FormRegistry.Version v = registry.find(form, versionParam.trim());
            if (v == null) {
                p.error = error(404, "Versiune necunoscuta pentru " + form.toUpperCase(Locale.ROOT) + ": " + versionParam);
                return p;
            }
            candidates = java.util.Collections.singletonList(v);
        }
        if (wantPdf && !auto && candidates.get(0).pdfJar == null) {
            p.error = error(404, "Versiunea " + candidates.get(0).id + " nu are generator PDF in oglinda");
            return p;
        }

        String zipPath = zipFile == null ? null : zipFile.getAbsolutePath();
        JSONArray tried = new JSONArray();
        Attempt chosen = null, first = null;
        for (FormRegistry.Version v : candidates) {
            Attempt a = attempt(registry, v, xml, wantPdf, auto, zipPath, optionMask);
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

        JSONObject out = new JSONObject();
        out.put("form", chosen.version.form);
        out.put("version", chosen.version.id);
        if (chosen.validatorVersion != null) out.put("validatorVersion", chosen.validatorVersion);
        if (chosen.pdfVersion != null) out.put("pdfVersion", chosen.pdfVersion);
        if (optionMask != null) out.put("options", optionMask);
        out.put("resultCode", chosen.result.resultCode);
        out.put("message", chosen.result.message);
        out.put("files", chosen.result.inMemory ? "memory" : "disk");
        out.put("detected", detected);
        if (auto) {
            JSONObject ad = new JSONObject();
            ad.put("accepted", accepted);
            ad.put("tried", tried);
            if (!accepted) ad.put("note", "Nicio versiune nu a acceptat fisierul; rezultatul este al versiunii curente");
            out.put("autodetect", ad);
        }
        p.chosen = chosen;
        p.out = out;
        return p;
    }

    /** The validator options of a form version (for example warnings instead of some errors) and whether it takes a ZIP. */
    @GET
    @Path("/forms/{form}/options")
    @Produces(MediaType.APPLICATION_JSON)
    public Response options(@PathParam("form") String form, @QueryParam("version") String version) {
        FormRegistry registry = FormRegistry.get();
        FormRegistry.Version v = registry.find(form, blank(version) ? "latest" : version);
        if (v == null) return error(404, "Formular sau versiune necunoscuta: " + form + " " + version);
        JSONObject out = new JSONObject();
        out.put("form", v.form);
        out.put("version", v.id);
        JSONArray list = new JSONArray();
        try {
            FormRegistry.Loaded loaded = registry.load(v);
            dec.Options[] opts = loaded.newValidator().getOptions();
            if (opts != null) {
                for (dec.Options o : opts) {
                    JSONObject j = new JSONObject();
                    j.put("value", o._options);
                    j.put("name", o._name);
                    if (o._comments != null) j.put("comments", o._comments);
                    list.put(j);
                }
            }
            PdfCreation creator = loaded.newPdfCreator();
            if (creator != null) {
                int zip = creator.getZipOption();
                out.put("zip", zip < 0 ? "not-allowed" : zip == 0 ? "optional" : "required");
            }
        } catch (Throwable e) {
            return error(500, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        out.put("options", list);
        return json(200, out);
    }

    static java.io.File saveTemp(InputStream in, String suffix) throws IOException {
        if (in == null) return null;
        java.io.File f = java.nio.file.Files.createTempFile(Result.workDir(), "anaf", suffix).toFile();
        java.nio.file.Files.copy(in, f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        if (f.length() == 0) {
            f.delete();
            return null;
        }
        return f;
    }

    static final class Attempt {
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

    private static Attempt attempt(FormRegistry registry, FormRegistry.Version v, String xml, boolean wantPdf, boolean auto,
                                   String zipPath, Long optionMask) {
        Attempt a = new Attempt();
        a.version = v;
        // While trying versions, a version is opened only for this request; the one used is kept open.
        FormRegistry.Loaded loaded = auto ? registry.open(v) : registry.load(v);
        try {
            Validation validator = loaded.newValidator();
            PdfCreation creator = wantPdf ? loaded.newPdfCreator() : null;
            try { a.validatorVersion = validator.getLastVersion(); } catch (Throwable ignored) { }
            try { if (creator != null) a.pdfVersion = creator.getLastVersion(); } catch (Throwable ignored) { }
            if (optionMask != null) validator.useOptions(optionMask);
            a.result = Result.fromXml(xml, v.form.toLowerCase(Locale.ROOT), validator, creator, zipPath, loaded.inMemory());
            a.failed = a.result.resultCode == Result.UNKNOWN_ERROR && !a.result.hasPdf();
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

    static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static int intEnv(String name, int fallback) {
        try {
            return Integer.parseInt(System.getenv(name));
        } catch (Exception e) {
            return fallback;
        }
    }

    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString(StandardCharsets.UTF_8.name());
    }

    static Response json(int status, JSONObject body) {
        return Response.status(status).entity(body.toString()).type(MediaType.APPLICATION_JSON).build();
    }

    static Response error(int status, String message) {
        JSONObject o = new JSONObject();
        o.put("resultCode", Result.UNKNOWN_ERROR);
        o.put("message", message);
        return json(status, o);
    }
}
