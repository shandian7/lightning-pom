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
package com.lightningpom.agent.file;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServiceLogStoreTest {

    private static final long MIB = 1024 * 1024;

    @Test
    void aTailReturnsTheNewestLinesAndSaysOlderOnesExist(@TempDir Path dir) {
        ServiceLogStore store = new ServiceLogStore(dir, 64 * MIB);
        String service = UUID.randomUUID().toString();
        try (ServiceLogStore.Sink sink = store.open(service, MIB, 5)) {
            sink.write("one\ntwo\nthree\nfour\nfive\n");
        }

        ServiceLogStore.Tail tail = store.tail(service, 2);
        assertEquals("four\nfive", tail.text());
        assertTrue(tail.truncated(), "three older lines were left behind");
        assertEquals(2, tail.lines());

        ServiceLogStore.Tail whole = store.tail(service, 50);
        assertEquals("one\ntwo\nthree\nfour\nfive", whole.text());
        assertFalse(whole.truncated());
        assertEquals(5, whole.lines());
    }

    @Test
    void aFullSegmentRotatesAndKeepsOnlyTheConfiguredArchives(@TempDir Path dir) {
        ServiceLogStore store = new ServiceLogStore(dir, 64 * MIB);
        String service = UUID.randomUUID().toString();
        try (ServiceLogStore.Sink sink = store.open(service, 16, 2)) {
            sink.write("aaaaaaaaa\n"); // 10 bytes
            sink.write("bbbbbbbbb\n"); // rotates the first into .1
            sink.write("ccccccccc\n"); // .1 is replaced; only the second and third survive
        }

        Path serviceDir = dir.resolve(service);
        assertTrue(Files.exists(serviceDir.resolve("service.log")));
        assertTrue(Files.exists(serviceDir.resolve("service.log.1")));
        assertFalse(Files.exists(serviceDir.resolve("service.log.2")), "keepFiles=2 keeps two files total");

        ServiceLogStore.Tail tail = store.tail(service, 100);
        assertTrue(tail.text().contains("ccccccccc"), "the newest line is present");
        assertTrue(tail.text().contains("bbbbbbbbb"), "the archive's line is present");
        assertFalse(tail.text().contains("aaaaaaaaa"), "the evicted archive is gone");
    }

    @Test
    void aTailCrossesSegmentsToFillTheRequestedLineCount(@TempDir Path dir) {
        ServiceLogStore store = new ServiceLogStore(dir, 64 * MIB);
        String service = UUID.randomUUID().toString();
        try (ServiceLogStore.Sink sink = store.open(service, 12, 5)) {
            sink.write("first\n"); // 6 bytes
            sink.write("second\n"); // rotates first into .1
            sink.write("third\n"); // rotates second; .1=second, .2=first
        }

        ServiceLogStore.Tail tail = store.tail(service, 3);
        assertEquals("first\nsecond\nthird", tail.text());
        assertFalse(tail.truncated());
    }

    @Test
    void clearRemovesEverySegmentAndAnswersTheCount(@TempDir Path dir) throws IOException {
        ServiceLogStore store = new ServiceLogStore(dir, 64 * MIB);
        String service = UUID.randomUUID().toString();
        try (ServiceLogStore.Sink sink = store.open(service, 12, 5)) {
            sink.write("first\n");
            sink.write("second\n");
            sink.write("third\n");
        }
        long files;
        try (Stream<Path> walk = Files.walk(dir.resolve(service))) {
            files = walk.filter(Files::isRegularFile).count();
        }
        assertTrue(files >= 2);

        assertEquals(files, store.clear(service));
        assertFalse(Files.exists(dir.resolve(service)));
        assertEquals("", store.tail(service, 10).text());
        assertEquals(0, store.clear(service), "a second clear removes nothing");
    }

    @Test
    void theGlobalQuotaEvictsTheOldestArchivesFirst(@TempDir Path dir) throws IOException {
        ServiceLogStore store = new ServiceLogStore(dir, 12);
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        try (ServiceLogStore.Sink sink = store.open(first, 8, 3)) {
            sink.write("aaaaaaaa"); // 8 bytes -> rotates into .1
            sink.write("bbbbbbbb"); // new current, .1 keeps aaaaaaaa
        }
        try (ServiceLogStore.Sink sink = store.open(second, 8, 3)) {
            sink.write("cccccccc"); // rotates into .1 and triggers the quota scan
            sink.write("dddddddd");
        }

        List<Path> archives;
        try (Stream<Path> walk = Files.walk(dir)) {
            archives = walk.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().startsWith("service.log."))
                    .toList();
        }
        assertTrue(
                archives.size() <= 2,
                "the global quota evicts archives across services, not only within one directory: " + archives);
        assertTrue(
                Files.exists(dir.resolve(first).resolve("service.log")),
                "a current file is never evicted, even when it is the oldest");
    }

    @Test
    void aDisabledStoreDropsWritesAndAnswersEmpty(@TempDir Path dir) throws IOException {
        ServiceLogStore store = ServiceLogStore.disabled();
        try (ServiceLogStore.Sink sink = store.open(UUID.randomUUID().toString(), MIB, 5)) {
            sink.write("ignored\n");
        }

        assertEquals("", store.tail(UUID.randomUUID().toString(), 10).text());
        assertEquals(0, store.clear(UUID.randomUUID().toString()));
        try (Stream<Path> walk = Files.list(dir)) {
            assertEquals(0, walk.count());
        }
    }
}
