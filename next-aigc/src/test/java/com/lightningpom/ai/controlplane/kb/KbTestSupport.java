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

import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.ai.core.kb.KbHashingEmbedder;
import com.lightningpom.ai.core.kb.KbHit;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.kb.KbDatasetStatus;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Shared fixtures for the knowledge-base tests in this package. */
final class KbTestSupport {

    static final TenantId TENANT = new TenantId(UUID.randomUUID());
    static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    private KbTestSupport() {}

    static KbDataset dataset(UUID id) {
        return new KbDataset(TENANT, id, "dataset", null, 50, 0.0, KbDatasetStatus.ACTIVE, "owner", NOW, NOW);
    }

    static KbHit hit(UUID datasetId, UUID documentId, String title, int ordinal, String content) {
        return hitWithHeading(datasetId, documentId, title, null, content);
    }

    static KbHit hitWithHeading(UUID datasetId, UUID documentId, String title, String heading, String content) {
        KbChunk chunk = new KbChunk(
                TENANT,
                UUID.randomUUID(),
                datasetId,
                documentId,
                title,
                KbSourceType.MANUAL,
                0,
                heading,
                content,
                new float[KbEmbedding.DIMENSIONS],
                1,
                NOW);
        return new KbHit(chunk, 0.9);
    }

    static KbService service(KbStore store) {
        return new KbService(
                store,
                new KbHashingEmbedder(),
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
    }

    static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    static List<String> fragmentContents(String system) {
        String[] parts = system.split("【知识片段 ");
        List<String> contents = new ArrayList<>();
        for (int i = 1; i < parts.length; i++) {
            String part = parts[i];
            String content = part.substring(part.indexOf("\n内容：") + "\n内容：".length());
            while (content.endsWith("\n")) {
                content = content.substring(0, content.length() - 1);
            }
            contents.add(content);
        }
        return contents;
    }

    static final class RecordingAudit implements AuditRecorder {
        final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
