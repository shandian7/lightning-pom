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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.pipeline.core.pipeline.ArtifactExpiredException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Temporary spool for runner manifests and artifact downloads; the database never stores file bytes. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineFiles {

    /**
     * A manifest is spooled to disk and streamed, so this is a refusal of the absurd rather than a memory
     * bound: a manifest past it is not a release, and the console could never page through it.
     */
    public static final long MAX_MANIFEST_BYTES = 16L * 1024 * 1024;

    private final FilePullGateway pulls;
    private final AgentStore agents;
    private final Path spool;

    public PipelineFiles(
            FilePullGateway pulls,
            AgentStore agents,
            @Value("${lightningpom.pipeline.spool-directory:${java.io.tmpdir}/lightningpom-pipelines}") Path spool) {
        this.pulls = pulls;
        this.agents = agents;
        this.spool = spool;
    }

    /**
     * Spools one manifest and hands it to the caller to stream. The file is deleted by {@link ManifestFile#close()},
     * so a page of a very large manifest never loads the whole list into memory - neither here nor in the caller.
     */
    public ManifestFile openManifest(AgentRecord runner, String relativePath) throws IOException {
        Files.createDirectories(spool);
        Path directory = Files.createTempDirectory(spool, "manifest-");
        Path file = directory.resolve("manifest.txt");
        try {
            pulls.pull(
                    runner,
                    new FilePullGateway.FilePull(UUID.randomUUID().toString(), "artifacts", relativePath, file));
            long bytes = Files.size(file);
            if (bytes > MAX_MANIFEST_BYTES) {
                throw new IOException("artifact manifest exceeds 16 MiB");
            }
            MessageDigest digest;
            try {
                digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException impossible) {
                throw new IllegalStateException("SHA-256 is not available", impossible);
            }
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return new ManifestFile(file, HexFormat.of().formatHex(digest.digest()), bytes);
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(file);
            Files.deleteIfExists(directory);
            throw e;
        }
    }

    public Manifest readManifest(AgentRecord runner, String relativePath) throws IOException {
        try (ManifestFile file = openManifest(runner, relativePath)) {
            if (file.bytes() > 1024 * 1024) {
                throw new IOException("artifact manifest exceeds 1 MiB");
            }
            return new Manifest(Files.readString(file.path()), file.sha256());
        }
    }

    public Path download(AgentRecord runner, String relativePath) throws IOException {
        Files.createDirectories(spool);
        Path directory = Files.createTempDirectory(spool, "download-");
        Path file = directory.resolve("artifact");
        try {
            pulls.pull(
                    runner,
                    new FilePullGateway.FilePull(UUID.randomUUID().toString(), "artifacts", relativePath, file));
            return file;
        } catch (RuntimeException e) {
            cleanup(file);
            return Failures.rethrow(e);
        }
    }

    public void cleanup(Path file) throws IOException {
        if (file == null) {
            return;
        }
        Files.deleteIfExists(file);
        Path parent = file.getParent();
        if (parent != null) {
            Files.deleteIfExists(parent);
        }
    }

    public AgentRecord runner(UUID tenantId, UUID runnerId) {
        return agents.findById(new TenantId(tenantId), new AgentId(runnerId))
                .filter(agent -> !agent.isRevoked())
                .orElseThrow(() -> new ArtifactExpiredException("pipeline runner is missing or revoked"));
    }

    public record Manifest(String text, String sha256) {}

    /**
     * A spooled manifest the caller streams and closes. {@code sha256} is computed while the bytes are copied
     * to the spool, so a caller that only needs the index never re-reads the file to digest it.
     */
    public record ManifestFile(Path path, String sha256, long bytes) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            Files.deleteIfExists(path);
            Path directory = path.getParent();
            if (directory != null) {
                Files.deleteIfExists(directory);
            }
        }
    }
}
