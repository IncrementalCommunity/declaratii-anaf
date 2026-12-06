package ro.incremental.anaf.declaratii;

import jakarta.annotation.Priority;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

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
 * 127.0.0.1 unless HOST says otherwise (HOST=0.0.0.0 to reach a card on this machine from elsewhere).
 */
@Provider
@Priority(Priorities.AUTHENTICATION)
public class AccessFilter implements ContainerRequestFilter {

    static final String TOKEN = env("ANAF_TOKEN");
    static final boolean TOKEN_FOR_ALL = "all".equalsIgnoreCase(env("ANAF_TOKEN_SCOPE"));

    @Context
    private HttpServletRequest request;

    @Override
    public void filter(ContainerRequestContext ctx) {
        String path = ctx.getUriInfo().getPath();
        if (path.startsWith("/")) path = path.substring(1);

        // A web page from another site may not drive this service through the visitor's browser (the browser on this
        // machine counts as "this machine" below): only the service's own page and ANAF_ALLOWED_ORIGINS may.
        String origin = ctx.getHeaderString("Origin");
        if (origin != null && !origin.equals("null") && !CORSFilter.ALLOWED.contains(origin) && !sameOrigin(origin, ctx)) {
            ctx.abortWith(deny(403, "Pagina " + origin + " nu are voie sa foloseasca serviciul (ANAF_ALLOWED_ORIGINS)").build());
            return;
        }
        if (ctx.getMethod().equalsIgnoreCase("OPTIONS")) return;   // CORS preflight

        if (path.isEmpty() || path.equals("available") || path.equals("robots.txt")) return;   // the page, liveness, robots
        boolean remote = !isLoopback(request == null ? null : request.getRemoteAddr());
        boolean signing = path.equals("forms/sign") || path.equals("pdf/sign") || path.startsWith("sign/");

        if (TOKEN != null && (remote || TOKEN_FOR_ALL)) {
            if (!tokenMatches(ctx.getHeaderString("Authorization"))) {
                ctx.abortWith(deny(401, "Lipseste sau este gresit tokenul (Authorization: Bearer ...)")
                        .header("WWW-Authenticate", "Bearer realm=\"declaratii-anaf\"").build());
            }
            return;
        }
        if (TOKEN == null && remote && signing) {
            ctx.abortWith(deny(403, "Semnarea de pe alt calculator cere ca serviciul sa aiba setat ANAF_TOKEN").build());
        }
    }

    private static boolean sameOrigin(String origin, ContainerRequestContext ctx) {
        try {
            java.net.URI o = java.net.URI.create(origin);
            String host = ctx.getHeaderString("Host");
            String self = host != null ? host : ctx.getUriInfo().getBaseUri().getAuthority();
            return o.getAuthority() != null && o.getAuthority().equalsIgnoreCase(self);
        } catch (Exception e) {
            return false;
        }
    }

    static boolean tokenRequiredFor(boolean remote) {
        return TOKEN != null && (remote || TOKEN_FOR_ALL);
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

    private static Response.ResponseBuilder deny(int status, String message) {
        JsonObject o = new JsonObject();
        o.put("resultCode", Result.UNKNOWN_ERROR);
        o.put("message", message);
        return Response.status(status).entity(o.toString()).type(MediaType.APPLICATION_JSON);
    }

    private static String env(String name) {
        String v = System.getenv(name);
        return v == null || v.trim().isEmpty() ? null : v.trim();
    }
}
