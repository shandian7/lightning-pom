package com.lightningpom.pipeline.core.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineStageConfigUpgraderTest {

    private static final UUID AGENT = UUID.randomUUID();

    @Test
    void releaseV1BecomesExplicitV2Targets() {
        PipelineReleaseTargetConfig target = new PipelineReleaseTargetConfig(AGENT, "root", "app/current", true, null);
        PipelineStageConfig v1 = PipelineStageConfig.release("build", List.of(target), null, null);

        PipelineStageConfigUpgrader.Upgraded upgraded =
                PipelineStageConfigUpgrader.upgrade(PipelineStageKind.RELEASE, 1, v1);

        assertEquals(2, upgraded.configVersion());
        assertEquals(List.of("build"), upgraded.config().upstreamStageKeys());
        assertEquals("build", upgraded.config().targets().getFirst().upstreamStageKey());
        assertTrue(upgraded.configJson().contains("\"upstreamStageKeys\""));
        assertTrue(upgraded.configJson().contains("\"upstreamStageKey\":\"build\""));
    }

    @Test
    void nonReleaseStaysV1AndV2ReleaseIsIdempotent() {
        PipelineStageConfig build = PipelineStageConfig.build(UUID.randomUUID());
        assertEquals(
                1,
                PipelineStageConfigUpgrader.upgrade(PipelineStageKind.BUILD, 1, build)
                        .configVersion());

        PipelineStageConfig v2 = PipelineStageConfig.releaseV2(
                List.of("build"),
                List.of(new PipelineReleaseTargetConfig(AGENT, "root", "app", true, "build")),
                null,
                null);
        PipelineStageConfigUpgrader.Upgraded again =
                PipelineStageConfigUpgrader.upgrade(PipelineStageKind.RELEASE, 2, v2);
        assertEquals(2, again.configVersion());
        assertSame(v2, again.config());
    }

    @Test
    void refusesIncompleteReleaseConfigs() {
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> PipelineStageConfigUpgrader.upgrade(PipelineStageKind.RELEASE, 1, PipelineStageConfig.empty()));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> PipelineStageConfigUpgrader.upgrade(
                        PipelineStageKind.RELEASE, 1, PipelineStageConfig.release("build", List.of(), null, null)));
        assertThrows(
                PipelineGraphInvalidException.class,
                () -> PipelineStageConfigUpgrader.upgrade(
                        PipelineStageKind.RELEASE,
                        1,
                        PipelineStageConfig.release(
                                "build",
                                List.of(new PipelineReleaseTargetConfig(AGENT, "root", "app", true, "other")),
                                null,
                                null)));
        assertThrows(
                PipelineFormatUnsupportedException.class,
                () -> PipelineStageConfigUpgrader.upgrade(PipelineStageKind.RELEASE, 3, PipelineStageConfig.empty()));
        assertThrows(
                PipelineFormatUnsupportedException.class,
                () -> PipelineStageConfigUpgrader.upgrade(
                        PipelineStageKind.BUILD, 2, PipelineStageConfig.build(UUID.randomUUID())));
    }
}
