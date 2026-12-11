/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.declaratii;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** multipart/form-data (RFC 7578): the parts of a request body by field name. */
final class Multipart {

    record Part(String name, String fileName, String contentType, byte[] bytes) {
    }

    private static final Pattern BOUNDARY = Pattern.compile("(?i)boundary=(\"([^\"]+)\"|[^;\\s]+)");
    // name="file" or name=file (.NET's MultipartFormDataContent writes unquoted values)
    private static final Pattern NAME = Pattern.compile("(?i);\\s*name=(?:\"([^\"]*)\"|([^;\\s]+))");
    private static final Pattern FILE_NAME = Pattern.compile("(?i);\\s*filename=(?:\"([^\"]*)\"|([^;\\s]+))");

    private Multipart() {
    }

    static Map<String, Part> parse(String contentType, byte[] body) throws IOException {
        Matcher bm = BOUNDARY.matcher(contentType);
        if (!bm.find()) throw new IOException("multipart/form-data fara boundary");
        String b = bm.group(2) != null ? bm.group(2) : bm.group(1);
        byte[] delimiter = ("--" + b).getBytes(StandardCharsets.ISO_8859_1);
        byte[] crlf = {'\r', '\n'};
        Map<String, Part> parts = new LinkedHashMap<>();

        int pos = indexOf(body, delimiter, 0);
        if (pos < 0) throw new IOException("multipart/form-data fara parti");
        while (true) {
            pos += delimiter.length;
            if (pos + 1 < body.length && body[pos] == '-' && body[pos + 1] == '-') break;   // closing delimiter
            if (pos + 1 < body.length && body[pos] == '\r' && body[pos + 1] == '\n') pos += 2;
            int headersEnd = indexOf(body, new byte[]{'\r', '\n', '\r', '\n'}, pos);
            if (headersEnd < 0) throw new IOException("multipart/form-data: parte fara antet");
            String headers = new String(body, pos, headersEnd - pos, StandardCharsets.UTF_8);
            int start = headersEnd + 4;
            int next = indexOf(body, concat(crlf, delimiter), start);
            if (next < 0) throw new IOException("multipart/form-data: parte neterminata");
            String name = null, fileName = null, type = null;
            for (String h : headers.split("\r\n")) {
                String lower = h.toLowerCase(Locale.ROOT);
                if (lower.startsWith("content-disposition:")) {
                    Matcher n = NAME.matcher(h);
                    if (n.find()) name = n.group(1) != null ? n.group(1) : n.group(2);
                    Matcher f = FILE_NAME.matcher(h);
                    if (f.find()) fileName = f.group(1) != null ? f.group(1) : f.group(2);
                } else if (lower.startsWith("content-type:")) {
                    type = h.substring(h.indexOf(':') + 1).trim();
                }
            }
            if (name != null) {
                // a repeated field (several files under one name) is kept as name#2, name#3...
                String key = name;
                for (int n = 2; parts.containsKey(key); n++) key = name + "#" + n;
                parts.put(key, new Part(name, fileName, type, Arrays.copyOfRange(body, start, next)));
            }
            pos = next + 2;
        }
        return parts;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    static int indexOf(byte[] data, byte[] pattern, int from) {
        outer:
        for (int i = Math.max(0, from); i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) if (data[i + j] != pattern[j]) continue outer;
            return i;
        }
        return -1;
    }
}
