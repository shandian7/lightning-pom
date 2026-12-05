package com.lightningpom.core.kb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The offline embedder this slice ships with: a 256-bucket hashed bag of words. It is deterministic, needs no
 * network or model key, and is good enough to exercise pgvector, hybrid ranking and the test bench. A deployment
 * that wants a hosted embedding model can replace the port without changing storage or the API.
 */
public final class KbEmbedding {

    public static final int DIMENSIONS = 256;
    public static final int MAX_CHUNK_CHARS = 800;

    private KbEmbedding() {}

    public static float[] embed(String text) {
        float[] vector = new float[DIMENSIONS];
        Map<String, Integer> counts = new HashMap<>();
        for (String token : tokens(text)) {
            counts.merge(token, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            int hash = hash(entry.getKey());
            int bucket = Math.floorMod(hash, DIMENSIONS);
            float sign = (hash & 1) == 0 ? 1f : -1f;
            vector[bucket] += sign * (1f + (float) Math.log(entry.getValue()));
        }
        normalize(vector);
        return vector;
    }

    public static double cosine(float[] left, float[] right) {
        if (left.length != right.length) {
            throw new IllegalArgumentException("vectors must have the same dimension");
        }
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            return 0;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    public static double lexical(String query, String content) {
        List<String> queryTokens = tokens(query);
        if (queryTokens.isEmpty()) {
            return 0;
        }
        List<String> contentTokens = tokens(content);
        Map<String, Integer> counts = new HashMap<>();
        for (String token : contentTokens) {
            counts.merge(token, 1, Integer::sum);
        }
        double matched = 0;
        for (String token : queryTokens) {
            Integer count = counts.get(token);
            if (count != null) {
                matched += 1 + Math.log(count);
            }
        }
        return matched / queryTokens.size();
    }

    public static List<Split> split(String title, String content) {
        String[] paragraphs = content.replace("\r\n", "\n").split("\\n\\s*\\n");
        List<Split> out = new ArrayList<>();
        String heading = title;
        StringBuilder current = new StringBuilder();
        for (String paragraph : paragraphs) {
            String trimmed = paragraph.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith("#")
                    || (trimmed.length() <= 40 && (trimmed.endsWith(":") || trimmed.endsWith("：")))) {
                if (!current.isEmpty()) {
                    out.add(new Split(heading, current.toString().trim()));
                    current = new StringBuilder();
                }
                heading = trimmed.replaceFirst("^#+\\s*", "")
                        .replaceFirst("[:：]$", "")
                        .trim();
                continue;
            }
            if (current.length() + trimmed.length() + 1 > MAX_CHUNK_CHARS && !current.isEmpty()) {
                out.add(new Split(heading, current.toString().trim()));
                current = new StringBuilder();
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(trimmed);
        }
        if (!current.isEmpty()) {
            out.add(new Split(heading, current.toString().trim()));
        }
        if (out.isEmpty() && !content.isBlank()) {
            out.add(new Split(title, content.trim()));
        }
        return out;
    }

    public static List<String> tokens(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int code = text.codePointAt(i);
            i += Character.charCount(code);
            if (Character.UnicodeScript.of(code) == Character.UnicodeScript.HAN) {
                if (!word.isEmpty()) {
                    out.add(word.toString().toLowerCase(Locale.ROOT));
                    word = new StringBuilder();
                }
                out.add(new String(Character.toChars(code)));
            } else if (Character.isLetterOrDigit(code)) {
                word.appendCodePoint(Character.toLowerCase(code));
            } else {
                if (!word.isEmpty()) {
                    out.add(word.toString().toLowerCase(Locale.ROOT));
                    word = new StringBuilder();
                }
            }
        }
        if (!word.isEmpty()) {
            out.add(word.toString().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static int hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return ((digest[0] & 0xff) << 24)
                    | ((digest[1] & 0xff) << 16)
                    | ((digest[2] & 0xff) << 8)
                    | (digest[3] & 0xff);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }

    private static void normalize(float[] vector) {
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        if (norm == 0) {
            return;
        }
        float scale = (float) (1 / Math.sqrt(norm));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
    }

    public record Split(String heading, String content) {}
}
