/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.ai.core.kb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Text utilities shared by every {@link KbEmbedder}: chunking, tokenization and the two ranking functions the
 * in-process store uses. The vectors themselves come from the configured embedder, so this class no longer owns
 * a model or a hash function.
 */
public final class KbEmbedding {

    /** Worst-first: lower score, then later input position, leaves the heap first. */
    private static final Comparator<RankedHit> WORST_FIRST = Comparator.comparingDouble(
                    (RankedHit hit) -> hit.hit().score())
            .thenComparing(Comparator.comparingInt(RankedHit::index).reversed());

    public static final int DIMENSIONS = 256;
    public static final int MAX_CHUNK_CHARS = 600;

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

    /**
     * Ranks chunks by cosine similarity to {@code query} and returns the best {@code limit} hits, best first.
     *
     * <p>This is the linear-scan ranker MySQL and SQLite use. It is numerically identical to mapping
     * {@link #cosine(float[], float[])} over every chunk and sorting the results, but avoids two costs that dominate
     * a large corpus: the query norm and its square root are computed once instead of once per chunk, and a bounded
     * min-heap keeps only the best {@code limit} hits instead of allocating a hit and sorting every chunk. Scores are
     * produced with the same operation order as {@link #cosine(float[], float[])} so callers cannot observe a
     * difference; only the work behind them changes. Equal scores keep their input order, matching the stable sort
     * this replaced, and a vector of a different dimension is refused exactly as {@link #cosine(float[], float[])}
     * refuses it.
     *
     * <p>Still O(n) in the number of chunks - a linear scan cannot become sublinear without an index (pgvector's
     * HNSW is that index). This removes constant factors, not the asymptotic cost.
     */
    public static List<KbHit> rankTopK(float[] query, List<KbChunk> chunks, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        double queryNorm = normSquared(query);
        double queryScale = Math.sqrt(queryNorm);
        PriorityQueue<RankedHit> best = new PriorityQueue<>(limit + 1, WORST_FIRST);
        for (int index = 0; index < chunks.size(); index++) {
            KbChunk chunk = chunks.get(index);
            float[] embedding = chunk.embedding();
            if (embedding.length != query.length) {
                throw new IllegalArgumentException("vectors must have the same dimension");
            }
            double dot = 0;
            double rightNorm = 0;
            for (int i = 0; i < embedding.length; i++) {
                dot += query[i] * embedding[i];
                rightNorm += embedding[i] * embedding[i];
            }
            double score = (queryNorm == 0 || rightNorm == 0) ? 0 : dot / (queryScale * Math.sqrt(rightNorm));
            RankedHit candidate = new RankedHit(new KbHit(chunk, score), index);
            if (best.size() < limit) {
                best.offer(candidate);
            } else if (WORST_FIRST.compare(candidate, best.peek()) > 0) {
                best.poll();
                best.offer(candidate);
            }
        }
        List<RankedHit> ranked = new ArrayList<>(best);
        ranked.sort(WORST_FIRST.reversed());
        List<KbHit> out = new ArrayList<>(ranked.size());
        for (RankedHit hit : ranked) {
            out.add(hit.hit());
        }
        return out;
    }

    private static double normSquared(float[] vector) {
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        return norm;
    }

    private record RankedHit(KbHit hit, int index) {}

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
            if (headingLike(trimmed)) {
                flush(out, heading, current);
                heading = headingOf(trimmed);
                continue;
            }
            if (trimmed.length() > MAX_CHUNK_CHARS) {
                flush(out, heading, current);
                appendHardSplit(out, heading, trimmed);
                continue;
            }
            if (current.length() + trimmed.length() + 1 > MAX_CHUNK_CHARS && !current.isEmpty()) {
                flush(out, heading, current);
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(trimmed);
        }
        flush(out, heading, current);
        if (out.isEmpty() && !content.isBlank()) {
            appendHardSplit(out, title, content.trim());
        }
        return out;
    }

    private static boolean headingLike(String trimmed) {
        return trimmed.startsWith("#") || (trimmed.length() <= 40 && (trimmed.endsWith(":") || trimmed.endsWith("：")));
    }

    private static String headingOf(String trimmed) {
        return trimmed.replaceFirst("^#+\\s*", "").replaceFirst("[:：]$", "").trim();
    }

    private static void flush(List<Split> out, String heading, StringBuilder current) {
        if (!current.isEmpty()) {
            out.add(new Split(heading, current.toString().trim()));
            current.setLength(0);
        }
    }

    private static void appendHardSplit(List<Split> out, String heading, String paragraph) {
        for (String piece : hardSplit(paragraph)) {
            out.add(new Split(heading, piece));
        }
    }

    /**
     * Splits one paragraph longer than {@link #MAX_CHUNK_CHARS} into pieces that respect the cap. A cut
     * prefers a sentence boundary in the second half of the window, then any whitespace, and falls back to
     * the hard limit. Every cut lands on a code-point boundary, so a surrogate pair is never left half in one
     * chunk and half in the next.
     */
    private static List<String> hardSplit(String paragraph) {
        List<String> pieces = new ArrayList<>();
        int start = 0;
        int length = paragraph.length();
        while (length - start > MAX_CHUNK_CHARS) {
            int cut = cutPoint(paragraph, start, start + MAX_CHUNK_CHARS);
            addPiece(pieces, paragraph.substring(start, cut));
            start = skipWhitespace(paragraph, cut);
        }
        if (start < length) {
            addPiece(pieces, paragraph.substring(start));
        }
        return pieces;
    }

    private static int cutPoint(String paragraph, int start, int limit) {
        int cut = sentenceBoundary(paragraph, start, limit);
        if (cut < 0) {
            cut = whitespaceBoundary(paragraph, start, limit);
        }
        if (cut < 0) {
            cut = limit;
        }
        int length = paragraph.length();
        if (cut > start
                && cut < length
                && Character.isHighSurrogate(paragraph.charAt(cut - 1))
                && Character.isLowSurrogate(paragraph.charAt(cut))) {
            cut--;
        }
        return cut;
    }

    private static void addPiece(List<String> pieces, String raw) {
        String piece = raw.trim();
        if (!piece.isEmpty()) {
            pieces.add(piece);
        }
    }

    private static int skipWhitespace(String paragraph, int start) {
        int index = start;
        while (index < paragraph.length() && Character.isWhitespace(paragraph.charAt(index))) {
            index++;
        }
        return index;
    }

    private static int sentenceBoundary(String text, int start, int limit) {
        int floor = start + MAX_CHUNK_CHARS / 2;
        for (int i = limit - 1; i >= floor; i--) {
            if (isSentenceEnd(text.charAt(i))) {
                return i + 1;
            }
        }
        return -1;
    }

    private static boolean isSentenceEnd(char ch) {
        return ch == '。'
                || ch == '！'
                || ch == '？'
                || ch == '；'
                || ch == '.'
                || ch == '!'
                || ch == '?'
                || ch == ';'
                || ch == '\n';
    }

    private static int whitespaceBoundary(String text, int start, int limit) {
        for (int i = limit - 1; i > start; i--) {
            if (Character.isWhitespace(text.charAt(i))) {
                return i;
            }
        }
        return -1;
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
