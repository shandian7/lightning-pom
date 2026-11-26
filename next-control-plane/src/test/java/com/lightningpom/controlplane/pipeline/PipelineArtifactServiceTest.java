package com.lightningpom.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineArtifactIndex;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Manifest pagination over a streamed file: the page is the smallest names after the cursor, and {@code hasMore}
 * tells the console whether another page exists without the service ever holding the whole list.
 */
@Tag("standalone-delivery")
class PipelineArtifactServiceTest {

    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");

    @TempDir
    Path directory;

    @Test
    void aPageIsTheSmallestNamesAfterTheCursor() throws Exception {
        PipelineFiles files = mock(PipelineFiles.class);
        when(files.openManifest(any(), any()))
                .thenAnswer(invocation -> spool("v2\n" + "file e.txt 5\n" + "file c.txt 3\n" + "file a.txt 1\n"
                        + "file d.txt 4\n" + "file b.txt 2\n"));

        PipelineArtifactService service = new PipelineArtifactService(files);
        PipelineArtifactIndex index = index();

        PipelineArtifactService.ManifestPage first = service.manifest(index, null, 2);
        assertEquals(
                List.of("a.txt", "b.txt"),
                first.entries().stream()
                        .map(PipelineArtifactService.Entry::name)
                        .toList());
        assertTrue(first.hasMore());
        assertEquals("b.txt", first.nextAfterPath());

        PipelineArtifactService.ManifestPage second = service.manifest(index, "b.txt", 2);
        assertEquals(
                List.of("c.txt", "d.txt"),
                second.entries().stream()
                        .map(PipelineArtifactService.Entry::name)
                        .toList());
        assertTrue(second.hasMore());

        PipelineArtifactService.ManifestPage last = service.manifest(index, "d.txt", 2);
        assertEquals(
                List.of("e.txt"),
                last.entries().stream().map(PipelineArtifactService.Entry::name).toList());
        assertFalse(last.hasMore());
    }

    @Test
    void aDownloadIsRefusedWhenTheManifestDoesNotNameThePath() throws Exception {
        PipelineFiles files = mock(PipelineFiles.class);
        when(files.openManifest(any(), any())).thenAnswer(invocation -> spool("v2\nfile app.jar 9\n"));

        PipelineArtifactService service = new PipelineArtifactService(files);
        assertThrows(IllegalArgumentException.class, () -> service.download(index(), "other.jar"));
    }

    /** A fresh spooled file per call: the service closes it, which deletes the file and its directory. */
    private PipelineFiles.ManifestFile spool(String text) throws Exception {
        Path directory = Files.createTempDirectory(this.directory, "spool-");
        Path manifest = directory.resolve("manifest.txt");
        Files.writeString(manifest, text);
        return new PipelineFiles.ManifestFile(manifest, "a".repeat(64), Files.size(manifest));
    }

    private static PipelineArtifactIndex index() {
        return new PipelineArtifactIndex(
                UUID.randomUUID(),
                TenantId.STANDALONE.value(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                "artifacts/config/1",
                "config/1/manifest.txt",
                "a".repeat(64),
                1,
                9,
                AT.plusSeconds(3600),
                AT);
    }
}
