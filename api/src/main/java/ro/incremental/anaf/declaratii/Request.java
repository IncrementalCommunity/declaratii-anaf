/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import com.sun.net.httpserver.HttpExchange;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One HTTP request: method, path (decoded), query, headers, body and, for multipart/form-data, its parts.
 * The body is read whole, up to ANAF_MAX_UPLOAD_MB (default 64).
 */
public final class Request {
    static final long MAX_BYTES = longEnv("ANAF_MAX_UPLOAD_MB", 64) * 1024 * 1024;

    final HttpExchange exchange;
    final String method;
    final String path;
    final Map<String, String> query = new HashMap<>();
    final Map<String, String> pathParams = new HashMap<>();
    private byte[] body;
    private Map<String, Multipart.Part> parts;

    Request(HttpExchange exchange) {
        this.exchange = exchange;
        this.method = exchange.getRequestMethod().toUpperCase();
        String raw = exchange.getRequestURI().getRawPath();
        this.path = URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8);
        String q = exchange.getRequestURI().getRawQuery();
        if (q != null) {
            for (String pair : q.split("&")) {
                if (pair.isEmpty()) continue;
                int i = pair.indexOf('=');
                String k = URLDecoder.decode(i < 0 ? pair : pair.substring(0, i), StandardCharsets.UTF_8);
                String v = i < 0 ? "" : URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8);
                query.putIfAbsent(k, v);
            }
        }
    }

    public String header(String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    public String remoteAddress() {
        return exchange.getRemoteAddress() == null ? null : exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    public String q(String name) {
        return query.get(name);
    }

    public boolean flag(String name) {
        String v = query.get(name);
        return v != null && (v.isEmpty() || v.equalsIgnoreCase("true") || v.equals("1"));
    }

    public String p(String name) {
        return pathParams.get(name);
    }

    public byte[] body() throws IOException {
        if (body == null) {
            try (InputStream in = exchange.getRequestBody()) {
                body = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, MAX_BYTES + 1));
            }
            if (body.length > MAX_BYTES) throw new TooLarge();
        }
        return body;
    }

    public InputStream bodyStream() throws IOException {
        return new ByteArrayInputStream(body());
    }

    public boolean isMultipart() {
        String t = header("Content-Type");
        return t != null && t.toLowerCase().startsWith(MediaType.MULTIPART_FORM_DATA);
    }

    private Map<String, Multipart.Part> parts() throws IOException {
        if (parts == null) parts = isMultipart() ? Multipart.parse(header("Content-Type"), body()) : new LinkedHashMap<>();
        return parts;
    }

    /** A multipart file field as a stream (an Upload, with the file's own name), or null. */
    public InputStream file(String name) throws IOException {
        Multipart.Part p = parts().get(name);
        return p == null ? null : new Upload(p.bytes(), p.fileName());
    }

    /** An uploaded file: its bytes and the name the client gave it (the name a ZIP keeps inside the PDF). */
    static final class Upload extends ByteArrayInputStream {
        final String fileName;

        Upload(byte[] bytes, String fileName) {
            super(bytes);
            this.fileName = fileName;
        }
    }

    /** Every file sent under a multipart field name (a field repeated for several files), in order. */
    public java.util.List<Multipart.Part> files(String name) throws IOException {
        java.util.List<Multipart.Part> out = new java.util.ArrayList<>();
        for (Map.Entry<String, Multipart.Part> e : parts().entrySet()) {
            if ((e.getKey().equals(name) || e.getKey().startsWith(name + "#")) && e.getValue().bytes().length > 0) out.add(e.getValue());
        }
        return out;
    }

    /** A multipart text field, or null. */
    public String field(String name) throws IOException {
        Multipart.Part p = parts().get(name);
        return p == null ? null : new String(p.bytes(), StandardCharsets.UTF_8);
    }

    /** The upload was larger than ANAF_MAX_UPLOAD_MB. */
    static final class TooLarge extends IOException {
        TooLarge() {
            super("Fisierul depaseste " + (MAX_BYTES / 1024 / 1024) + " MB (ANAF_MAX_UPLOAD_MB)");
        }
    }

    private static long longEnv(String name, long fallback) {
        try {
            return Long.parseLong(System.getenv(name));
        } catch (Exception e) {
            return fallback;
        }
    }
}
