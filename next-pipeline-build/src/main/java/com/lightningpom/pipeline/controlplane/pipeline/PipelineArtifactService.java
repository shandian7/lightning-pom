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

import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.pipeline.core.pipeline.PipelineArtifactIndex;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Manifest pagination and traversal-safe artifact downloads through the runner file channel. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineArtifactService {

    private final PipelineFiles files;

    public PipelineArtifactService(PipelineFiles files) {
        this.files = files;
    }

    /**
     * One page of the manifest, read by streaming the spooled file.
     *
     * <p>The manifest is not loaded or sorted as a whole: the page is the smallest {@code limit} names greater
     * than {@code afterPath}, found with a bounded heap while the file is read once. Memory is O(limit), not
     * O(manifest), which is what makes a very large manifest a slow read rather than an out-of-memory risk.
     */
    public ManifestPage manifest(PipelineArtifactIndex index, String afterPath, int limit) throws IOException {
        if (limit < 1 || limit > 200) {
            throw new IllegalArgumentException("limit must be between 1 and 200");
        }
        try (PipelineFiles.ManifestFile manifest =
                files.openManifest(files.runner(index.tenantId(), index.runnerId()), index.manifestPath())) {
            // A max-heap by name: the largest of the candidates is the one dropped when the page overflows.
            PriorityQueue<BuildArtifact> page = new PriorityQueue<>(
                    Comparator.comparing(BuildArtifact::name).reversed());
            boolean more = false;
            try (BufferedReader reader = Files.newBufferedReader(manifest.path(), StandardCharsets.UTF_8)) {
                boolean sized = BuildArtifacts.isSizedHeader(reader.readLine());
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    BuildArtifact artifact = BuildArtifacts.parseEntry(line.trim(), sized);
                    if (afterPath != null
                            && !afterPath.isBlank()
                            && artifact.name().compareTo(afterPath) <= 0) {
                        continue;
                    }
                    page.add(artifact);
                    if (page.size() > limit) {
                        page.poll();
                        more = true;
                    }
                }
            }
            List<BuildArtifact> ordered = new ArrayList<>(page);
            ordered.sort(Comparator.comparing(BuildArtifact::name));
            String next = ordered.isEmpty() ? afterPath : ordered.getLast().name();
            return new ManifestPage(
                    ordered.stream()
                            .map(artifact -> new Entry(
                                    artifact.name(), artifact.directory() ? "dir" : "file", artifact.sizeBytes()))
                            .toList(),
                    next,
                    more);
        }
    }

    public Download download(PipelineArtifactIndex index, String path) throws IOException {
        if (path == null || path.isBlank() || path.startsWith("/") || path.contains("\\") || path.contains("..")) {
            throw new IllegalArgumentException("artifact path must name one file in the manifest");
        }
        try (PipelineFiles.ManifestFile manifest =
                files.openManifest(files.runner(index.tenantId(), index.runnerId()), index.manifestPath())) {
            if (!namedIn(manifest.path(), path)) {
                throw new IllegalArgumentException("artifact path is not in the manifest");
            }
        }
        String relative = BuildArtifacts.runDirectory(index.configId().toString(), index.buildNo()) + "/" + path;
        Path file = files.download(files.runner(index.tenantId(), index.runnerId()), relative);
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            files.cleanup(file);
            throw e;
        }
        return new Download(file, path, size);
    }

    /** Streams the manifest once, looking for one name; the file is not parsed into a list to answer this. */
    private static boolean namedIn(Path manifest, String path) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
            boolean sized = BuildArtifacts.isSizedHeader(reader.readLine());
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (BuildArtifacts.parseEntry(line.trim(), sized).name().equals(path)) {
                    return true;
                }
            }
        }
        return false;
    }

    public record Entry(String name, String kind, long sizeBytes) {}

    public record ManifestPage(List<Entry> entries, String nextAfterPath, boolean hasMore) {
        public ManifestPage {
            entries = List.copyOf(entries);
        }
    }

    public record Download(Path file, String name, long sizeBytes) {}
}
