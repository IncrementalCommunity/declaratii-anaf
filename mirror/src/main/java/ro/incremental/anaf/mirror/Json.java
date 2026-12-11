/*
 * Copyright (c) 2016-2026 Alex Proca
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-EasyForMe-Commercial
 */

package ro.incremental.anaf.mirror;

import java.util.Collection;
import java.util.Map;

/**
 * Writes maps, lists, strings, numbers and booleans as JSON, keeping the order of the maps given: indented by
 * {@link #write}, on one line by {@link #compact}. Used for the service's answers; nothing here parses JSON.
 */
public final class Json {

    private Json() {
    }

    public static String compact(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, -1);
        return out.toString();
    }

    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value, 0);
        return out.append('\n').toString();
    }

    private static void write(StringBuilder out, Object v, int depth) {
        if (v == null) {
            out.append("null");
        } else if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) {
                out.append("{}");
                return;
            }
            boolean flat = depth < 0;
            out.append(flat ? "{" : "{\n");
            int i = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                indent(out, depth + 1);
                string(out, String.valueOf(e.getKey()));
                out.append(flat ? ":" : ": ");
                write(out, e.getValue(), flat ? -1 : depth + 1);
                if (++i < m.size()) out.append(',');
                if (!flat) out.append('\n');
            }
            indent(out, depth);
            out.append('}');
        } else if (v instanceof Collection<?> c) {
            if (c.isEmpty()) {
                out.append("[]");
                return;
            }
            boolean flat = depth < 0;
            out.append(flat ? "[" : "[\n");
            int i = 0;
            for (Object o : c) {
                indent(out, depth + 1);
                write(out, o, flat ? -1 : depth + 1);
                if (++i < c.size()) out.append(',');
                if (!flat) out.append('\n');
            }
            indent(out, depth);
            out.append(']');
        } else if (v instanceof Object[] arr) {
            write(out, java.util.Arrays.asList(arr), depth);
        } else if (v instanceof Number || v instanceof Boolean) {
            out.append(v);
        } else {
            string(out, v.toString());
        }
    }

    private static void indent(StringBuilder out, int depth) {
        if (depth > 0) out.append("    ".repeat(depth));
    }

    private static void string(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        out.append('"');
    }
}
