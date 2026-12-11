/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Who may call the service.
 *
 *   ANAF_TOKEN=<secret>        callers present "Authorization: Bearer <secret>"
 *   ANAF_TOKEN_SCOPE=remote    (default) only calls from another machine need the token; this machine is trusted
 *   ANAF_TOKEN_SCOPE=all       every call needs it, also from this machine (for example behind a local reverse proxy)
 *
 * Signing sends the card's PIN, so it is refused from another machine unless ANAF_TOKEN is set. The service listens on
 * 127.0.0.1 unless HOST says otherwise (HOST=0.0.0.0 to reach a card on this machine from elsewhere). A web page from
 * another site may not drive the service through a visitor's browser: only the service's own page and the pages in
 * ANAF_ALLOWED_ORIGINS may.
 */
final class AccessFilter {

    static final String TOKEN = env("ANAF_TOKEN");
    static final boolean TOKEN_FOR_ALL = "all".equalsIgnoreCase(env("ANAF_TOKEN_SCOPE"));

    private AccessFilter() {
    }

    /** null when the request may go on, else the refusal to send. */
    static Response check(Request r) {
        String path = r.path.startsWith("/") ? r.path.substring(1) : r.path;

        String origin = r.header("Origin");
        if (origin != null && !origin.equals("null") && !CORSFilter.ALLOWED.contains(origin) && !sameOrigin(origin, r)) {
            return deny(403, "Pagina " + origin + " nu are voie sa foloseasca serviciul (ANAF_ALLOWED_ORIGINS)");
        }
        if (r.method.equals("OPTIONS")) return null;   // CORS preflight

        // the page, its help (ANAF's DUKIntegrator help as HTML), liveness and robots are public
        if (path.isEmpty() || path.equals("validare") || path.equals("available") || path.equals("robots.txt") || path.equals("despre")
                || path.equals("ajutor") || path.startsWith("ajutor/") || path.equals("portal.css") || path.equals("portal.js")
                || path.equals("easyforme.png")) return null;
        // SPV checks its own key and callers (SpvService.guard); version and status are public
        if (path.equals("spv") || path.startsWith("spv/") || path.startsWith("archive/") || path.equals("version") || path.equals("status")) return null;
        boolean remote = !isLoopback(r.remoteAddress());
        boolean signing = path.equals("forms/sign") || path.equals("pdf/sign") || path.startsWith("sign/");

        if (TOKEN != null && (remote || TOKEN_FOR_ALL)) {
            if (!tokenMatches(r.header("Authorization"))) {
                return Response.status(401).type(MediaType.APPLICATION_JSON)
                        .entity(error("Lipseste sau este gresit tokenul (Authorization: Bearer ...)"))
                        .header("WWW-Authenticate", "Bearer realm=\"declaratii-anaf\"").build();
            }
            return null;
        }
        if (TOKEN == null && remote && signing) {
            return deny(403, "Semnarea de pe alt calculator cere ca serviciul sa aiba setat ANAF_TOKEN");
        }
        return null;
    }

    private static boolean sameOrigin(String origin, Request r) {
        try {
            java.net.URI o = java.net.URI.create(origin);
            String self = r.header("Host");
            return o.getAuthority() != null && self != null && o.getAuthority().equalsIgnoreCase(self);
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean tokenMatches(String header) {
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) return false;
        byte[] given = header.substring(7).trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(given, TOKEN.getBytes(StandardCharsets.UTF_8));
    }

    static boolean isLoopback(String address) {
        if (address == null) return false;
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }

    private static String error(String message) {
        JsonObject o = new JsonObject();
        o.put("resultCode", Result.UNKNOWN_ERROR);
        o.put("message", message);
        return o.toString();
    }

    private static Response deny(int status, String message) {
        return Response.status(status).entity(error(message)).type(MediaType.APPLICATION_JSON).build();
    }

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }
}
