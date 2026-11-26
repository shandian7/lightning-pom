package com.lightningpom.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.pipeline.ArtifactExpiredException;
import com.lightningpom.core.port.FilePullGateway;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The spool the artifact channel depends on: digest while spooling, a hard ceiling, and cleanup. */
@Tag("standalone-delivery")
class PipelineFilesTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentRecord AGENT = new AgentRecord(
            AgentId.random(),
            TENANT,
            "runner-1",
            "302a0607",
            "1.0.0",
            java.time.Instant.EPOCH,
            java.time.Instant.EPOCH,
            null);

    @TempDir
    Path directory;

    @Test
    void aManifestIsSpooledWithItsDigestAndRemovedOnClose() throws Exception {
        PipelineFiles files =
                new PipelineFiles(writing("v2\nfile app.jar 9\n"), agents(AGENT), directory.resolve("spool"));

        Path spooled;
        try (PipelineFiles.ManifestFile manifest = files.openManifest(AGENT, "config/1/manifest.txt")) {
            spooled = manifest.path();
            assertTrue(Files.exists(spooled));
            assertEquals(18, manifest.bytes());
            assertEquals(64, manifest.sha256().length());
            assertEquals("v2\nfile app.jar 9\n", Files.readString(spooled));
        }
        assertFalse(Files.exists(spooled), "closing the manifest removes the spooled file");
        assertFalse(Files.exists(spooled.getParent()), "and the directory it lived in");
    }

    @Test
    void aManifestOverTheLegacyCeilingIsRefused() {
        byte[] huge = new byte[1024 * 1024 + 1];
        PipelineFiles files = new PipelineFiles(writingBytes(huge), agents(AGENT), directory.resolve("spool"));

        assertThrows(IOException.class, () -> files.readManifest(AGENT, "config/1/manifest.txt"));
    }

    @Test
    void aRevokedRunnerCannotOpenItsArtifacts() {
        AgentRecord revoked = new AgentRecord(
                AGENT.id(),
                TENANT,
                "runner-1",
                "302a0607",
                "1.0.0",
                java.time.Instant.EPOCH,
                java.time.Instant.EPOCH,
                java.time.Instant.EPOCH);
        PipelineFiles files = new PipelineFiles(writing("v2\n"), agents(revoked), directory.resolve("spool"));

        assertThrows(
                ArtifactExpiredException.class,
                () -> files.runner(TENANT.value(), AGENT.id().value()));
    }

    @Test
    void aDownloadIsSpooledAndItsDirectoryCleaned() throws Exception {
        PipelineFiles files = new PipelineFiles(writing("bytes"), agents(AGENT), directory.resolve("spool"));

        Path file = files.download(AGENT, "config/1/app.jar");
        assertEquals("bytes", Files.readString(file));
        files.cleanup(file);

        assertFalse(Files.exists(file));
    }

    private static FilePullGateway writing(String content) {
        return writingBytes(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static FilePullGateway writingBytes(byte[] content) {
        return (runner, pull) -> {
            try {
                Files.createDirectories(pull.destination().getParent());
                Files.write(pull.destination(), content);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return new FilePullGateway.Pulled(
                    pull.destination(), content.length, com.lightningpom.protocol.OpaqueBytes.fromHex("a".repeat(64)));
        };
    }

    private static AgentStore agents(AgentRecord agent) {
        AgentStore store = mock(AgentStore.class);
        when(store.findById(any(), any())).thenReturn(Optional.of(agent));
        return store;
    }
}
