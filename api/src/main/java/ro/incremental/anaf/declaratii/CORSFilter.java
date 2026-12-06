package ro.incremental.anaf.declaratii;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.ext.Provider;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Cross-origin access only for the web pages named in ANAF_ALLOWED_ORIGINS (comma-separated, such as
 * https://app.example.ro); the service's own page needs none. Every answer also asks search engines not to index it.
 *
 * Created on 14/04/16.
 */
@Provider
public class CORSFilter implements ContainerResponseFilter {

    static final Set<String> ALLOWED = Arrays.stream(String.valueOf(System.getenv("ANAF_ALLOWED_ORIGINS")).split(","))
            .map(String::trim).filter(s -> !s.isEmpty() && !s.equals("null")).collect(Collectors.toSet());

    @Override
    public void filter(ContainerRequestContext request, ContainerResponseContext response) {
        String origin = request.getHeaderString("Origin");
        if (origin != null && ALLOWED.contains(origin)) {
            response.getHeaders().add("Access-Control-Allow-Origin", origin);
            response.getHeaders().add("Vary", "Origin");
            response.getHeaders().add("Access-Control-Allow-Headers", "origin, content-type, accept, authorization");
            response.getHeaders().add("Access-Control-Allow-Methods", "GET, POST, OPTIONS, HEAD");
            response.getHeaders().add("Access-Control-Expose-Headers",
                    "X-Result-Code, X-Validation-Message, X-Form, X-Form-Version, X-Detected-By, X-Files, X-Sha256");
            response.getHeaders().add("Access-Control-Max-Age", "1209600");
        }
        response.getHeaders().add("X-Robots-Tag", "noindex, nofollow, noarchive");
    }
}
