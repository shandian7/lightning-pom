package com.lightningpom.core.kb;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Text utilities shared by every {@link KbEmbedder}: chunking, tokenization and the two ranking functions the
 * in-process store uses. The vectors themselves come from the configured embedder, so this class no longer owns
 * a model or a hash function.
 */
public final class KbEmbedding {

    public static final int DIMENSIONS = 256;
    public static final int MAX_CHUNK_CHARS = 800;

    private KbEmbedding() {}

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

    public record Split(String heading, String content) {}
}
