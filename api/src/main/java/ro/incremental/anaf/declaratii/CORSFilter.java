/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import com.sun.net.httpserver.Headers;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Cross-origin access only for the web pages named in ANAF_ALLOWED_ORIGINS (comma-separated, such as
 * https://app.example.ro); the service's own page needs none. Every answer also asks search engines not to index it.
 */
final class CORSFilter {

    static final Set<String> ALLOWED = Arrays.stream(String.valueOf(System.getenv("ANAF_ALLOWED_ORIGINS")).split(","))
            .map(String::trim).filter(s -> !s.isEmpty() && !s.equals("null")).collect(Collectors.toSet());

    private CORSFilter() {
    }

    static void decorate(Request request, Headers response) {
        String origin = request.header("Origin");
        if (origin != null && ALLOWED.contains(origin)) {
            response.add("Access-Control-Allow-Origin", origin);
            response.add("Vary", "Origin");
            response.add("Access-Control-Allow-Headers", "origin, content-type, accept, authorization");
            response.add("Access-Control-Allow-Methods", "GET, POST, OPTIONS, HEAD");
            response.add("Access-Control-Expose-Headers",
                    "X-Result-Code, X-Validation-Message, X-Form, X-Form-Version, X-Detected-By, X-Files, X-Sha256");
            response.add("Access-Control-Max-Age", "1209600");
        }
        response.add("X-Robots-Tag", "noindex, nofollow, noarchive");
    }
}
