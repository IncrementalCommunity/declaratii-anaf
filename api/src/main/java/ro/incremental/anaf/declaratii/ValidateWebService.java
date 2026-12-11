/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;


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
public class ValidateWebService {

    private static final String indexHtml = Portal.wrap(cacheResource("index.html"), "/validare");
    public Response index() {
        return Response.ok(indexHtml, MediaType.TEXT_HTML + ";charset=utf-8").build();
    }
    public String robots() {
        return "User-agent: *\nDisallow: /\n";
    }
    public String available() {
        return "yes";
    }
    public Response upload(InputStream file, String decName,
                           boolean validateOnly) {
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

    /** DUKIntegrator's help (ajutor.chm, ANAF 2012, as HTML) from the class path. */
    public Response help(String path) throws IOException {
        if (path == null || path.contains("..") || path.startsWith("/")) return FormsWebService.error(404, "Nu exista");
        InputStream in = ValidateWebService.class.getClassLoader().getResourceAsStream("ajutor/" + path);
        if (in == null) return FormsWebService.error(404, "Nu exista /ajutor/" + path);
        byte[] bytes;
        try (in) {
            bytes = in.readAllBytes();
        }
        String lower = path.toLowerCase(Locale.ROOT);
        String type = lower.endsWith(".html") ? MediaType.TEXT_HTML + ";charset=utf-8" : lower.endsWith(".css") ? "text/css"
                : lower.endsWith(".png") ? "image/png" : lower.endsWith(".jpg") ? "image/jpeg" : MediaType.APPLICATION_OCTET_STREAM;
        return Response.ok(bytes, type).build();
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
