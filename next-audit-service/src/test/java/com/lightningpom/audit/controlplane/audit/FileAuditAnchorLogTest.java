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
package com.lightningpom.audit.controlplane.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditAnchor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The log's own promises, independent of any chain: one line per witness, nothing overwritten, nothing guessed.
 *
 * <p>The keeper's arithmetic is only as good as the file it reads, and the file's job is to make a contradiction
 * impossible to append. That is the property tested here - not the comparison, but the refusals: a lower sequence,
 * a different hash at a sequence already recorded, and a line the reader cannot parse all stop the caller instead
 * of quietly becoming the newest truth.
 */
class FileAuditAnchorLogTest {

    private static final TenantId TENANT = TenantId.parse("00000000-0000-0000-0000-0000000000d1");
    private static final Instant AT = Instant.parse("2026-12-03T00:00:00Z");
    private static final String HASH_A = "a".repeat(64);
    private static final String HASH_B = "b".repeat(64);

    @Test
    void whatWasPublishedIsWhatTheNextReaderSees(@TempDir Path dir) {
        FileAuditAnchorLog log = new FileAuditAnchorLog(dir.resolve("anchors"));
        assertTrue(log.enabled());
        assertTrue(log.latest(TENANT).isEmpty(), "a tenant nobody anchored has no line");

        log.publish(new AuditAnchor(TENANT, 7, HASH_A, AT));

        AuditAnchor read =
                new FileAuditAnchorLog(dir.resolve("anchors")).latest(TENANT).orElseThrow();
        assertEquals(7, read.seq());
        assertEquals(HASH_A, read.hash());
        assertEquals(AT, read.publishedAt());
    }

    @Test
    void eachTenantKeepsItsOwnFile(@TempDir Path dir) throws IOException {
        Path anchors = dir.resolve("anchors");
        FileAuditAnchorLog log = new FileAuditAnchorLog(anchors);
        TenantId other = TenantId.parse("00000000-0000-0000-0000-0000000000d2");

        log.publish(new AuditAnchor(TENANT, 1, HASH_A, AT));
        log.publish(new AuditAnchor(other, 9, HASH_B, AT));

        try (var files = Files.list(anchors)) {
            assertEquals(2, files.count(), "one file per tenant, or a reader cannot tell whose head it holds");
        }
        assertEquals(1, log.latest(TENANT).orElseThrow().seq());
        assertEquals(9, log.latest(other).orElseThrow().seq());
    }

    /**
     * A head behind the last witness is a removal. Accepting it would make the log agree with the removal, which
     * is the one thing this file exists to prevent.
     */
    @Test
    void aSequenceBehindTheLastWitnessIsRefusedAndTheFileIsLeftAlone(@TempDir Path dir) throws IOException {
        Path anchors = dir.resolve("anchors");
        FileAuditAnchorLog log = new FileAuditAnchorLog(anchors);
        log.publish(new AuditAnchor(TENANT, 5, HASH_A, AT));
        long before = sizeOf(anchors);

        assertThrows(IllegalStateException.class, () -> log.publish(new AuditAnchor(TENANT, 4, HASH_B, AT)));

        assertEquals(before, sizeOf(anchors), "a refused anchor must not reach the file");
    }

    @Test
    void aDifferentHashAtTheSameSequenceIsRefused(@TempDir Path dir) {
        FileAuditAnchorLog log = new FileAuditAnchorLog(dir.resolve("anchors"));
        log.publish(new AuditAnchor(TENANT, 5, HASH_A, AT));

        IllegalStateException refusal =
                assertThrows(IllegalStateException.class, () -> log.publish(new AuditAnchor(TENANT, 5, HASH_B, AT)));

        assertTrue(refusal.getMessage().contains("different hash"), refusal.getMessage());
    }

    /** The same witness twice is what a second control-plane instance produces; it is not a contradiction. */
    @Test
    void theSameWitnessTwiceIsSkippedRatherThanAppended(@TempDir Path dir) throws IOException {
        Path anchors = dir.resolve("anchors");
        FileAuditAnchorLog log = new FileAuditAnchorLog(anchors);
        log.publish(new AuditAnchor(TENANT, 5, HASH_A, AT));
        long before = sizeOf(anchors);

        log.publish(new AuditAnchor(TENANT, 5, HASH_A, AT.plusSeconds(60)));

        assertEquals(before, sizeOf(anchors), "a repeated witness is the same fact, not a second line");
    }

    /**
     * The newest line is the one the comparison depends on. A reader that skipped it would report on an older
     * witness and call the tail intact, which is worse than refusing to answer.
     */
    @Test
    void aLineTheReaderCannotParseIsRefusedRatherThanSkipped(@TempDir Path dir) throws IOException {
        Path anchors = Files.createDirectories(dir.resolve("anchors"));
        Path file = anchors.resolve(TENANT + ".anchor");
        Files.writeString(
                file,
                "# header\n1\t" + HASH_A + "\t" + AT.toEpochMilli() + "\nnot-an-anchor\n",
                StandardCharsets.UTF_8);

        FileAuditAnchorLog log = new FileAuditAnchorLog(anchors);

        IllegalStateException refusal = assertThrows(IllegalStateException.class, () -> log.latest(TENANT));
        assertTrue(refusal.getMessage().contains("cannot parse"), refusal.getMessage());
    }

    @Test
    void theHeaderIsWrittenOnceAndExplainsTheFormat(@TempDir Path dir) throws IOException {
        Path anchors = dir.resolve("anchors");
        FileAuditAnchorLog log = new FileAuditAnchorLog(anchors);
        log.publish(new AuditAnchor(TENANT, 1, HASH_A, AT));
        log.publish(new AuditAnchor(TENANT, 2, HASH_B, AT));

        List<String> lines = Files.readAllLines(anchors.resolve(TENANT + ".anchor"), StandardCharsets.UTF_8);

        assertEquals(3, lines.size(), "one header and two witnesses: " + lines);
        assertTrue(lines.getFirst().startsWith("# lightningpom audit anchor log v1"), lines.getFirst());
        assertTrue(lines.getFirst().contains("seq"), "the header has to say what the columns are");
    }

    private static long sizeOf(Path anchors) throws IOException {
        try (var files = Files.list(anchors)) {
            return files.mapToLong(file -> {
                        try {
                            return Files.size(file);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .sum();
        }
    }
}
