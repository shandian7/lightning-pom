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

import com.lightningpom.ai.controlplane.kb.KbService.DocumentView;
import com.lightningpom.ai.core.kb.KbChunk;
import com.lightningpom.ai.core.kb.KbDocument;
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.ai.core.kb.KbSourceType;
import com.lightningpom.ai.core.kb.KbStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.kb.KbDataset;
import com.lightningpom.core.security.Principal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Document ingestion and chunk embedding for {@link KbService}. */
final class KbIngestSupport {

    private final KbStore store;
    private final KbEmbedder embedder;
    private final AuditRecorder audit;
    private final Clock clock;
    private final KbService host;

    KbIngestSupport(KbStore store, KbEmbedder embedder, AuditRecorder audit, Clock clock, KbService host) {
        this.store = store;
        this.embedder = embedder;
        this.audit = audit;
        this.clock = clock;
        this.host = host;
    }

    DocumentView ingest(
            Principal caller, UUID datasetId, String title, KbSourceType sourceType, String sourceRef, String content) {
        KbService.requireManage(caller);
        KbDataset dataset =
                datasetId == null ? host.ensureDefaultDataset(caller) : host.requireDataset(caller, datasetId);
        requireDocumentInput(title, content, sourceType, sourceRef);
        Instant now = clock.instant();
        UUID documentId = UUID.randomUUID();
        List<KbEmbedding.Split> splits = KbEmbedding.split(title, content);
        if (splits.isEmpty()) {
            throw new IllegalArgumentException("the document produced no chunks");
        }
        List<KbChunk> chunks = new ArrayList<>();
        for (int i = 0; i < splits.size(); i++) {
            KbEmbedding.Split split = splits.get(i);
            chunks.add(new KbChunk(
                    caller.tenant(),
                    UUID.randomUUID(),
                    dataset.id(),
                    documentId,
                    title,
                    sourceType,
                    i,
                    split.heading(),
                    split.content(),
                    embedder.embed(caller.tenant(), split.content()),
                    KbEmbedding.tokens(split.content()).size(),
                    now));
        }
        KbDocument document = new KbDocument(
                caller.tenant(),
                documentId,
                dataset.id(),
                title,
                sourceType,
                sourceRef,
                chunks.size(),
                caller.id(),
                now,
                now);
        store.createDocument(document, chunks);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                KbService.CREATE_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of(
                        "subject", title,
                        "kind", sourceType.name(),
                        "count", chunks.size(),
                        "datasetId", dataset.id().toString()),
                now));
        return DocumentView.of(document);
    }

    private static void requireDocumentInput(String title, String content, KbSourceType sourceType, String sourceRef) {
        if (title == null || title.isBlank() || title.length() > 200) {
            throw new IllegalArgumentException("a document title is required and at most 200 characters");
        }
        if (content == null || content.isBlank() || content.length() > KbService.MAX_CONTENT_CHARS) {
            throw new IllegalArgumentException("document content is required and at most 1 MiB");
        }
        if (sourceType == null) {
            throw new IllegalArgumentException("a document source type is required");
        }
        if (sourceRef != null && sourceRef.length() > 200) {
            throw new IllegalArgumentException("a source reference is at most 200 characters");
        }
    }
}
