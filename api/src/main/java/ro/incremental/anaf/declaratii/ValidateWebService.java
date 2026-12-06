package ro.incremental.anaf.declaratii;

import jakarta.ws.rs.*;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.jersey.media.multipart.FormDataParam;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The page, the liveness check and /upload, with the current manifest's version of each form.
 *
 *   POST /upload                      multipart: file (XML), decName (d300) -> the PDF, or 422 JSON with why it failed
 *   POST /upload?validateOnly=true    the same without making a PDF -> 200 JSON {resultCode, message, decName}
 *
 * Nothing is kept: each request's files are deleted before the answer is sent.
 *
 * Created by Alex Proca <alex.proca@gmail.com> on 18/03/16.
 */
@Path("/")
public class ValidateWebService {

    private static final String indexHtml = cacheResource("index.html");

    @GET
    @Produces(MediaType.TEXT_HTML + ";charset=utf-8")
    public Response index() {
        return Response.ok(indexHtml).build();
    }

    @GET
    @Path("/robots.txt")
    @Produces(MediaType.TEXT_PLAIN)
    public String robots() {
        return "User-agent: *\nDisallow: /\n";
    }

    @GET
    @Path("/available")
    @Produces(MediaType.TEXT_PLAIN)
    public String available() {
        return "yes";
    }

    @POST
    @Path("/upload")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    @Produces({"application/pdf", MediaType.APPLICATION_JSON})
    public Response upload(@FormDataParam("file") InputStream file, @FormDataParam("decName") String decName,
                           @QueryParam("validateOnly") @DefaultValue("false") boolean validateOnly) {
        if (file == null || decName == null || decName.isBlank()) {
            return json(400, new Result("Lipseste fisierul XML sau numele declaratiei (decName)", Result.UNKNOWN_ERROR));
        }
        String name = decName.trim().toLowerCase(Locale.ROOT);
        Result result;
        try {
            result = Result.current(FormsWebService.read(file), name, !validateOnly);
        } catch (IOException e) {
            return json(400, new Result("Fisierul XML nu poate fi citit: " + e.getMessage(), Result.UNKNOWN_ERROR));
        }
        try {
            if (validateOnly) return json(200, result);
            if (!result.hasPdf()) return json(422, result);
            return Response.ok(result.pdf(), "application/pdf")
                    .header("Content-Disposition", "attachment; filename=\"" + name + ".pdf\"")
                    .header("X-Result-Code", result.resultCode)
                    .header("X-Files", result.inMemory ? "memory" : "disk")
                    // URL-encoded: the validator's report has line breaks, which a header cannot carry
                    .header("X-Validation-Message", URLEncoder.encode(result.message, StandardCharsets.UTF_8))
                    .build();
        } catch (IOException e) {
            return json(500, new Result(e.getMessage(), Result.UNKNOWN_ERROR));
        } finally {
            result.cleanup();
        }
    }

    private static Response json(int status, Result r) {
        return Response.status(status).entity(r.toJSON()).type(MediaType.APPLICATION_JSON).build();
    }

    private static String cacheResource(String resource) {
        InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource);
        if (in == null) return "";
        StringBuilder result = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) result.append(line).append('\n');
        } catch (IOException e) {
            e.printStackTrace();
        }
        return result.toString();
    }
}
