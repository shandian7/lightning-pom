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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineLogStore;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.protocol.BuildLogStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Append-only NDJSON chunks with server-assigned sequence numbers and a hard per-stage byte budget. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineLogSink {

    private static final int MAX_CHUNK_BYTES = 256 * 1024;
    private static final int MAX_CHUNK_ENTRIES = 1000;

    private final PipelineRunQueries runs;
    private final PipelineStageQueries stages;
    private final PipelineLogStore logs;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();
    private final long maxBytes;

    public PipelineLogSink(
            PipelineRunQueries runs,
            PipelineStageQueries stages,
            PipelineLogStore logs,
            UnitOfWork unitOfWork,
            Clock clock,
            @Value("${lightningpom.pipeline.log.max-bytes-per-stage:52428800}") long maxBytes) {
        this.runs = runs;
        this.stages = stages;
        this.logs = logs;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.maxBytes = maxBytes <= 0 ? 50L * 1024 * 1024 : maxBytes;
    }

    public void write(PipelineRun run, PipelineStageRun stage, BuildLogStream stream, String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        PipelineRun currentRun = runs.findRun(run.tenantId(), run.id()).orElse(null);
        if (currentRun == null || currentRun.isTerminal()) {
            return;
        }
        PipelineStageRun current = stages.findStage(run.tenantId(), stage.id()).orElse(stage);
        long cursor = current.logCursor();
        long used = current.logBytes();
        List<Map<String, Object>> entries = new ArrayList<>();
        StringBuilder chunk = new StringBuilder();
        int chunkBytes = 0;
        for (int offset = 0; offset < text.length(); ) {
            int end = partEnd(text, offset);
            String part = text.substring(offset, end);
            offset = end;
            byte[] encoded = line(cursor, stream, part).getBytes(StandardCharsets.UTF_8);
            if (used + encoded.length > maxBytes) {
                flush(run, current, cursor, chunk, chunkBytes);
                long markerSeq = cursor + entries.size();
                String marker = line(markerSeq, BuildLogStream.STDERR, "log truncated: max bytes per stage reached");
                byte[] markerBytes = marker.getBytes(StandardCharsets.UTF_8);
                Instant at = clock.instant();
                unitOfWork.run(() -> {
                    logs.appendLog(
                            run.tenantId(),
                            run.id(),
                            current.id(),
                            run.fencingToken(),
                            markerSeq,
                            markerSeq,
                            marker,
                            markerBytes.length,
                            at);
                    logs.markLogTruncated(run.tenantId(), current.id(), run.fencingToken(), at);
                });
                return;
            }
            if (chunkFull(chunk, chunkBytes, encoded.length, entries.size())) {
                flush(run, current, cursor, chunk, chunkBytes);
                cursor += entries.size();
                entries = new ArrayList<>();
                chunk = new StringBuilder();
                chunkBytes = 0;
            }
            chunk.append(line(cursor + entries.size(), stream, part));
            chunkBytes += encoded.length;
            used += encoded.length;
            entries.add(Map.of("seq", cursor + entries.size() - 1));
        }
        if (!chunk.isEmpty()) {
            flush(run, current, cursor, chunk, chunkBytes);
        }
    }

    private static int partEnd(String text, int offset) {
        int end = Math.min(text.length(), offset + 16_384);
        if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return end;
    }

    private static boolean chunkFull(StringBuilder chunk, int chunkBytes, int encodedBytes, int entryCount) {
        return !chunk.isEmpty() && (chunkBytes + encodedBytes > MAX_CHUNK_BYTES || entryCount == MAX_CHUNK_ENTRIES);
    }

    private String line(long seq, BuildLogStream stream, String text) {
        try {
            return mapper.writeValueAsString(Map.of("seq", seq, "stream", stream.name(), "text", text)) + "\n";
        } catch (RuntimeException e) {
            throw new IllegalStateException("cannot encode pipeline log entry", e);
        }
    }

    private void flush(PipelineRun run, PipelineStageRun stage, long cursor, StringBuilder chunk, int bytes) {
        if (chunk.isEmpty()) {
            return;
        }
        long lines = chunk.toString().lines().count();
        Instant at = clock.instant();
        unitOfWork.run(() -> logs.appendLog(
                run.tenantId(),
                run.id(),
                stage.id(),
                run.fencingToken(),
                cursor,
                cursor + lines - 1,
                chunk.toString(),
                bytes,
                at));
    }
}
