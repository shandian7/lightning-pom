package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantArtifactLink;
import com.lightningpom.pipeline.core.pipeline.PipelineCrossTenantRunLink;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcPipelineCrossTenantArtifactLinkStoreTest {

    @TempDir
    Path dir;

    @Test
    void artifactReferenceIsIdempotentAndBoundToItsRunLink() {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("artifact-link.db"))) {
            CrossTenantPipelineTestSeed.Seed seed = CrossTenantPipelineTestSeed.seed(fixture);
            JdbcPipelineCrossTenantRunLinkStore runLinks = new JdbcPipelineCrossTenantRunLinkStore(fixture.jdbc());
            PipelineCrossTenantRunLink runLink = runLinks.link(new PipelineCrossTenantRunLink(
                    UUID.randomUUID(),
                    seed.parent().tenantId(),
                    seed.parent().run().id(),
                    seed.parent().stage().id(),
                    seed.parent().definitionId(),
                    seed.child().tenantId(),
                    seed.child().run().id(),
                    seed.child().definitionId(),
                    UUID.randomUUID(),
                    "",
                    1,
                    PipelineCrossTenantRunLink.Mode.SYNC,
                    PipelineCrossTenantRunLink.State.PENDING,
                    0,
                    CrossTenantPipelineTestSeed.AT,
                    null,
                    null,
                    null,
                    null,
                    CrossTenantPipelineTestSeed.AT,
                    CrossTenantPipelineTestSeed.AT));
            JdbcPipelineCrossTenantArtifactLinkStore store =
                    new JdbcPipelineCrossTenantArtifactLinkStore(fixture.jdbc());
            PipelineCrossTenantArtifactLink link = new PipelineCrossTenantArtifactLink(
                    UUID.randomUUID(),
                    runLink.id(),
                    seed.parent().tenantId(),
                    seed.parent().run().id(),
                    seed.parent().stage().id(),
                    seed.child().tenantId(),
                    seed.child().run().id(),
                    seed.child().stage().id(),
                    seed.artifact().id(),
                    CrossTenantPipelineTestSeed.AT);

            assertEquals(link.id(), store.link(link).id());
            assertEquals(link.id(), store.link(withId(link, UUID.randomUUID())).id());
            assertThrows(PipelineConflictException.class, () -> store.link(withRunLink(link, UUID.randomUUID())));
        }
    }

    private static PipelineCrossTenantArtifactLink withId(PipelineCrossTenantArtifactLink link, UUID id) {
        return new PipelineCrossTenantArtifactLink(
                id,
                link.runLinkId(),
                link.parentTenantId(),
                link.parentRunId(),
                link.parentStageRunId(),
                link.childTenantId(),
                link.childRunId(),
                link.childStageRunId(),
                link.artifactIndexId(),
                link.createdAt());
    }

    private static PipelineCrossTenantArtifactLink withRunLink(PipelineCrossTenantArtifactLink link, UUID runLinkId) {
        return new PipelineCrossTenantArtifactLink(
                link.id(),
                runLinkId,
                link.parentTenantId(),
                link.parentRunId(),
                link.parentStageRunId(),
                link.childTenantId(),
                link.childRunId(),
                link.childStageRunId(),
                link.artifactIndexId(),
                link.createdAt());
    }
}
