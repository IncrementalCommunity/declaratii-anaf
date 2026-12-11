/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** An HTTP answer: status, content type, headers and a body (text, bytes or a file). */
public final class Response {
    final int status;
    final String type;
    final Object entity;
    final List<String[]> headers;

    private Response(int status, String type, Object entity, List<String[]> headers) {
        this.status = status;
        this.type = type;
        this.entity = entity;
        this.headers = headers;
    }

    public static Builder ok() {
        return new Builder(200);
    }

    public static Builder ok(Object entity) {
        return new Builder(200).entity(entity);
    }

    public static Builder ok(Object entity, String type) {
        return new Builder(200).entity(entity).type(type);
    }

    public static Builder status(int status) {
        return new Builder(status);
    }

    public static Builder noContent() {
        return new Builder(204);
    }

    public static final class Builder {
        private final int status;
        private String type;
        private Object entity;
        private final List<String[]> headers = new ArrayList<>();

        Builder(int status) {
            this.status = status;
        }

        public Builder entity(Object entity) {
            this.entity = entity;
            return this;
        }

        public Builder type(String type) {
            this.type = type;
            return this;
        }

        public Builder header(String name, Object value) {
            if (value != null) headers.add(new String[]{name, String.valueOf(value)});
            return this;
        }

        public Response build() {
            String t = type;
            if (t == null) t = entity instanceof String ? MediaType.TEXT_PLAIN + ";charset=utf-8" : MediaType.APPLICATION_OCTET_STREAM;
            if (t.equals(MediaType.APPLICATION_JSON)) t = MediaType.APPLICATION_JSON + ";charset=utf-8";
            return new Response(status, t, entity, headers);
        }
    }

    long length() {
        if (entity instanceof byte[] b) return b.length;
        if (entity instanceof File f) return f.length();
        return -1;
    }
}
