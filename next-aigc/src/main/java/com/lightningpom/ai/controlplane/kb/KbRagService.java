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
package com.lightningpom.ai.controlplane.kb;

import com.lightningpom.ai.controlplane.ai.AiChatMessage;
import com.lightningpom.core.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Chat-side RAG injection. Retrieval failures degrade to the original conversation, never to a failed chat. */
public final class KbRagService {

    private static final int MAX_SOURCES = 8;
    private static final int MAX_CONTENT_CHARS = 1_000;
    private static final int MAX_TOTAL_CHARS = 6_000;

    private final KbService kb;

    public KbRagService(KbService kb) {
        this.kb = kb;
    }

    public record Source(
            UUID documentId, UUID datasetId, String documentTitle, String heading, double score, int ordinal) {}

    public record Trace(String stage, String status, long millis, String detail) {}

    public record Injection(List<AiChatMessage> messages, List<Source> sources, Trace trace) {}

    public Injection inject(Principal caller, List<UUID> datasetIds, List<AiChatMessage> messages) {
        List<AiChatMessage> original = messages == null ? List.of() : messages;
        String query = null;
        for (int i = original.size() - 1; i >= 0; i--) {
            if ("user".equals(original.get(i).role())) {
                query = original.get(i).content();
                break;
            }
        }
        if (query == null || query.isBlank()) {
            return new Injection(original, List.of(), new Trace("RETRIEVE", "SKIPPED", 0, "no user message"));
        }
        long started = System.nanoTime();
        KbService.SearchView view;
        try {
            view = kb.retrieve(caller, query, KbService.Mode.HYBRID, null, datasetIds, "chat");
        } catch (RuntimeException failure) {
            long millis = (System.nanoTime() - started) / 1_000_000;
            return new Injection(
                    original,
                    List.of(),
                    new Trace("RETRIEVE", "FAILED", millis, failure.getClass().getSimpleName()));
        }
        long millis = (System.nanoTime() - started) / 1_000_000;
        if (view.hits().isEmpty()) {
            return new Injection(original, List.of(), new Trace("RETRIEVE", "EMPTY", millis, "no hits"));
        }
        List<Source> sources = new ArrayList<>();
        StringBuilder fragments = new StringBuilder();
        int total = 0;
        for (KbService.HitView hit : view.hits()) {
            if (sources.size() >= MAX_SOURCES || total >= MAX_TOTAL_CHARS) {
                break;
            }
            String content = clip(hit.content(), MAX_CONTENT_CHARS);
            fragments
                    .append("\n\n【知识片段 ")
                    .append(sources.size() + 1)
                    .append("】\n标题：")
                    .append(hit.title())
                    .append("\n章节：")
                    .append(hit.heading() == null ? "" : hit.heading())
                    .append("\n相关度：")
                    .append(String.format(java.util.Locale.ROOT, "%.2f", hit.score()))
                    .append("\n内容：")
                    .append(content);
            total += content.length();
            sources.add(new Source(
                    hit.documentId(), hit.datasetId(), hit.title(), hit.heading(), hit.score(), hit.ordinal()));
        }
        String system = "你可以参考下面的知识库片段回答用户。片段可能不完整；如果片段不足以回答，请明确说明，不要编造。" + fragments;
        List<AiChatMessage> augmented = new ArrayList<>();
        augmented.add(new AiChatMessage("system", system));
        augmented.addAll(original);
        return new Injection(
                List.copyOf(augmented),
                List.copyOf(sources),
                new Trace("INJECT", "OK", millis, "sources=" + sources.size()));
    }

    private static String clip(String value, int maximum) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }
}
