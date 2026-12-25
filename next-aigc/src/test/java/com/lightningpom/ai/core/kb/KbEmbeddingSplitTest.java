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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class KbEmbeddingSplitTest {

    @Test
    void splitsALongParagraphIntoChunksAtMostTheCap() {
        String longParagraph = "a".repeat(2_000);

        List<KbEmbedding.Split> splits = KbEmbedding.split("手册", longParagraph);

        assertEquals(List.of(600, 600, 600, 200), sizes(splits));
        assertTrue(splits.stream().allMatch(split -> split.content().length() <= KbEmbedding.MAX_CHUNK_CHARS));
        assertEquals(longParagraph, joins(splits));
        assertTrue(splits.stream().allMatch(split -> "手册".equals(split.heading())));
    }

    @Test
    void cutsALongParagraphAtSentenceEndsWhenOneFits() {
        String sentence = "这是一个测试句子。";
        String paragraph = sentence.repeat(100);

        List<KbEmbedding.Split> splits = KbEmbedding.split("SOP", paragraph);

        assertEquals(List.of(594, 306), sizes(splits));
        assertTrue(splits.stream().allMatch(split -> split.content().endsWith("。")));
        assertEquals(paragraph, joins(splits));
    }

    @Test
    void prefersWhitespaceWhenThereIsNoSentenceEnd() {
        String paragraph = "word ".repeat(200).trim();

        List<KbEmbedding.Split> splits = KbEmbedding.split("manual", paragraph);

        assertTrue(splits.size() >= 2);
        assertTrue(splits.stream().allMatch(split -> split.content().length() <= KbEmbedding.MAX_CHUNK_CHARS));
        assertTrue(splits.stream().allMatch(split -> split.content().endsWith("word")));
        assertEquals(paragraph, splits.stream().map(KbEmbedding.Split::content).collect(Collectors.joining(" ")));
    }

    @Test
    void neverSplitsASurrogatePairAtTheCap() {
        String paragraph = "a" + "😀".repeat(400);

        List<KbEmbedding.Split> splits = KbEmbedding.split("表情", paragraph);

        assertTrue(splits.stream().allMatch(split -> split.content().length() <= KbEmbedding.MAX_CHUNK_CHARS));
        assertEquals(599, splits.getFirst().content().length());
        assertEquals(paragraph, joins(splits));
        for (KbEmbedding.Split split : splits) {
            assertWellFormed(split.content());
        }
    }

    @Test
    void aLongParagraphKeepsTheHeadingItFollows() {
        String body = "a".repeat(700);

        List<KbEmbedding.Split> splits = KbEmbedding.split("手册", "# 备份步骤\n\n" + body);

        assertEquals(List.of(600, 100), sizes(splits));
        assertTrue(splits.stream().allMatch(split -> "备份步骤".equals(split.heading())));
        assertEquals(body, joins(splits));
    }

    @Test
    void keepsAParagraphOfExactlyTheCapInOneChunk() {
        assertEquals(List.of(600), sizes(KbEmbedding.split("手册", "b".repeat(600))));
        assertEquals(List.of(600, 1), sizes(KbEmbedding.split("手册", "b".repeat(601))));
    }

    private static List<Integer> sizes(List<KbEmbedding.Split> splits) {
        return splits.stream().map(split -> split.content().length()).toList();
    }

    private static String joins(List<KbEmbedding.Split> splits) {
        return splits.stream().map(KbEmbedding.Split::content).collect(Collectors.joining());
    }

    private static void assertWellFormed(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                assertTrue(
                        i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1)),
                        "lone high surrogate at index " + i);
                i++;
            } else {
                assertFalse(Character.isLowSurrogate(ch), "lone low surrogate at index " + i);
            }
        }
    }
}
