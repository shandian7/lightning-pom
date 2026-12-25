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

import static com.lightningpom.ai.controlplane.kb.KbTestSupport.dataset;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.fragmentContents;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.hit;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.owner;
import static com.lightningpom.ai.controlplane.kb.KbTestSupport.service;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.ai.AiChatMessage;
import com.lightningpom.ai.core.kb.KbHit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KbRagServiceTest {

    @Test
    void prependsOneSystemKnowledgeMessageOnAHit() {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        store.hits(List.of(hit(datasetId, documentId, "备份手册", 0, "先检查磁盘空间是否已满")));
        KbRagService rag = new KbRagService(service(store));
        List<AiChatMessage> original =
                List.of(new AiChatMessage("system", "既有系统消息"), new AiChatMessage("user", "磁盘空间"));

        KbRagService.Injection injection = rag.inject(owner(), List.of(datasetId), original);

        assertEquals(3, injection.messages().size());
        assertEquals("system", injection.messages().getFirst().role());
        assertTrue(injection.messages().getFirst().content().contains("知识片段"));
        assertTrue(injection.messages().getFirst().content().contains("磁盘空间"));
        assertEquals(
                original, injection.messages().subList(1, injection.messages().size()));
        assertEquals("INJECT", injection.trace().stage());
        assertEquals("OK", injection.trace().status());
        assertEquals("sources=1", injection.trace().detail());
        assertEquals(1, injection.sources().size());
        assertEquals(documentId, injection.sources().getFirst().documentId());
        assertEquals(datasetId, injection.sources().getFirst().datasetId());
        assertEquals("备份手册", injection.sources().getFirst().documentTitle());
    }

    @Test
    void anEmptyResultKeepsTheConversationAndTracesEmpty() {
        UUID datasetId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        store.hits(List.of());
        KbRagService rag = new KbRagService(service(store));
        List<AiChatMessage> original = List.of(new AiChatMessage("user", "nothing here"));

        KbRagService.Injection injection = rag.inject(owner(), List.of(datasetId), original);

        assertEquals(original, injection.messages());
        assertTrue(injection.sources().isEmpty());
        assertEquals("RETRIEVE", injection.trace().stage());
        assertEquals("EMPTY", injection.trace().status());
    }

    @Test
    void aRetrievalFailureDegradesToAFailedTraceWithoutThrowing() {
        UUID datasetId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        store.failure(new IllegalStateException("store down"));
        KbRagService rag = new KbRagService(service(store));
        List<AiChatMessage> original = List.of(new AiChatMessage("user", "磁盘空间"));

        KbRagService.Injection injection = rag.inject(owner(), List.of(datasetId), original);

        assertEquals(original, injection.messages());
        assertTrue(injection.sources().isEmpty());
        assertEquals("RETRIEVE", injection.trace().stage());
        assertEquals("FAILED", injection.trace().status());
        assertEquals("IllegalStateException", injection.trace().detail());
    }

    @Test
    void capsSourcesAtEightAndClipsEachFragment() {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        List<KbHit> hits = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            hits.add(hit(datasetId, documentId, "手册", i, "x".repeat(700)));
        }
        store.hits(hits);
        KbRagService rag = new KbRagService(service(store));

        KbRagService.Injection injection =
                rag.inject(owner(), List.of(datasetId), List.of(new AiChatMessage("user", "q")));

        assertEquals(8, injection.sources().size());
        List<String> fragments =
                fragmentContents(injection.messages().getFirst().content());
        assertEquals(8, fragments.size());
        assertTrue(fragments.stream().allMatch(content -> content.length() <= 1_000));
        assertEquals(5_600, fragments.stream().mapToInt(String::length).sum());
    }

    @Test
    void capsTheTotalFragmentCharsAtSixThousand() {
        UUID datasetId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        StubKbStore store = new StubKbStore();
        store.dataset(dataset(datasetId));
        List<KbHit> hits = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            hits.add(hit(datasetId, documentId, "手册", i, "y".repeat(1_200)));
        }
        store.hits(hits);
        KbRagService rag = new KbRagService(service(store));

        KbRagService.Injection injection =
                rag.inject(owner(), List.of(datasetId), List.of(new AiChatMessage("user", "q")));

        assertEquals(6, injection.sources().size(), "the seventh fragment would cross the total budget");
        List<String> fragments =
                fragmentContents(injection.messages().getFirst().content());
        assertEquals(6, fragments.size());
        assertTrue(fragments.stream().allMatch(content -> content.length() == 1_000));
        assertEquals(6_000, fragments.stream().mapToInt(String::length).sum());
    }
}
