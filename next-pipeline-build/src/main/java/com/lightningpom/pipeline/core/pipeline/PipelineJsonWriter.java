package com.lightningpom.pipeline.core.pipeline;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * JSON token helpers shared by the deterministic pipeline snapshot/config writers.
 *
 * <p>The shared kernel keeps the same helpers for its own writers, but they are not visible across a
 * module boundary, so this service carries the copy its snapshot writer needs.
 */
final class PipelineJsonWriter {

    private PipelineJsonWriter() {}

    static void rawField(StringBuilder out, String name, String json) {
        comma(out);
        out.append(quote(name)).append(':').append(json);
    }

    static void uuids(StringBuilder out, String name, List<UUID> values) {
        if (values.isEmpty()) {
            return;
        }
        comma(out);
        out.append(quote(name)).append(":[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            out.append(quote(values.get(index).toString()));
        }
        out.append(']');
    }

    static void strings(StringBuilder out, String name, List<String> values) {
        if (values.isEmpty()) {
            return;
        }
        comma(out);
        out.append(quote(name)).append(":[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            out.append(quote(values.get(index)));
        }
        out.append(']');
    }

    static void comma(StringBuilder out) {
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
    }

    static void field(StringBuilder out, String name, Object value) {
        if (value == null) {
            return;
        }
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
        out.append(quote(name))
                .append(':')
                .append(value instanceof UUID || value instanceof String ? quote(value.toString()) : value);
    }

    static void map(StringBuilder out, String name, Map<String, String> values) {
        if (values.isEmpty()) {
            return;
        }
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
        out.append(quote(name)).append(":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append(quote(entry.getKey())).append(':').append(quote(entry.getValue()));
        }
        out.append('}');
    }

    static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(value.length() + 16).append('\"');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '\"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append("\\u").append(HexFormat.of().toHexDigits(current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        return out.append('\"').toString();
    }
}
