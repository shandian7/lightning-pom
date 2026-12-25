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

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/** Segment listing, range reads, line splitting and deletion for {@link ServiceLogStore}. */
final class ServiceLogFiles {

    static final int READ_BUFFER = 8 * 1024;

    private ServiceLogFiles() {}

    static List<Path> segmentsNewestFirst(Path directory) {
        List<Path> segments = new ArrayList<>();
        Path current = directory.resolve(ServiceLogStore.CURRENT_NAME);
        if (Files.isRegularFile(current)) {
            segments.add(current);
        }
        for (int index = 1;
                Files.isRegularFile(directory.resolve(ServiceLogStore.CURRENT_NAME + "." + index));
                index++) {
            segments.add(directory.resolve(ServiceLogStore.CURRENT_NAME + "." + index));
        }
        return segments;
    }

    static String readRange(Path file, long from, int bytes) {
        try (RandomAccessFile handle = new RandomAccessFile(file.toFile(), "r")) {
            handle.seek(from);
            byte[] buffer = new byte[bytes];
            int read = handle.read(buffer);
            if (read < 0) {
                return "";
            }
            return new String(buffer, 0, read, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the service log " + file, e);
        }
    }

    /** Splits one chunk into lines; a chunk that starts mid-file drops its partial first line. */
    static List<String> splitLines(String text, boolean dropFirstPartial) {
        if (text.isEmpty()) {
            return List.of();
        }
        String normal = text.replace("\r\n", "\n").replace('\r', '\n');
        String[] raw = normal.split("\n", -1);
        int end = raw[raw.length - 1].isEmpty() ? raw.length - 1 : raw.length;
        return Arrays.stream(raw, dropFirstPartial ? 1 : 0, end).toList();
    }

    static int deleteTree(Path directory) {
        if (!Files.isDirectory(directory)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> walk = Files.walk(directory)) {
            List<Path> files = walk.filter(Files::isRegularFile).toList();
            for (Path file : files) {
                Files.deleteIfExists(file);
                removed++;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot clear the service logs under " + directory, e);
        }
        try {
            Files.deleteIfExists(directory);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot remove the service log directory " + directory, e);
        }
        return removed;
    }
}
