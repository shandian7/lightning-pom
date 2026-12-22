package com.lightningpom.pipeline.core.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The step row's shape and the ceiling that makes the log bounded by construction. */
class BuildReleaseStepTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");

    @Test
    void aPullBelongsToTheBatchAndEveryOtherStepBelongsToOneTarget() {
        assertThrows(
                IllegalArgumentException.class,
                () -> step(1, UUID.randomUUID(), BuildReleaseStepKind.PULL, "x"),
                "a pull is shared; naming one target would hide that from the reader");
        assertThrows(
                IllegalArgumentException.class,
                () -> step(1, null, BuildReleaseStepKind.PUSH, "x"),
                "a push without its target is a line nobody can place");
        assertEquals(
                BuildReleaseStepKind.PUSH,
                step(1, UUID.randomUUID(), BuildReleaseStepKind.PUSH, "x").kind());
    }

    @Test
    void theDetailAndTheSequenceAreBounded() {
        assertThrows(
                IllegalArgumentException.class, () -> step(0, UUID.randomUUID(), BuildReleaseStepKind.FINISH, "x"));
        assertThrows(
                IllegalArgumentException.class,
                () -> step(
                        1,
                        UUID.randomUUID(),
                        BuildReleaseStepKind.FINISH,
                        "d".repeat(BuildReleaseStep.MAX_DETAIL_CHARS + 1)),
                "the column is the contract; clipping happens before the record is built");
        assertEquals(
                BuildReleaseStep.MAX_DETAIL_CHARS,
                step(1, UUID.randomUUID(), BuildReleaseStepKind.FINISH, "d".repeat(BuildReleaseStep.MAX_DETAIL_CHARS))
                        .detail()
                        .length());
    }

    @Test
    void theCeilingIsTheArithmeticOfTheRequestsOwnLimits() {
        // Forwards and backwards: a capture and a push per artifact, a rollback step per file, and the
        // per-target steps around them.
        int expected = BuildReleaseBatch.MAX_TARGETS * (BuildArtifacts.MAX_ARTIFACTS * 3 + 4)
                + BuildArtifacts.MAX_ARTIFACTS
                + 1;
        assertEquals(
                expected,
                BuildReleaseStep.MAX_STEPS_PER_BATCH,
                "the ceiling must follow the request limits; a future step added without redoing this"
                        + " arithmetic is what the runner's counter is there to catch");
        assertTrue(
                expected >= BuildReleaseBatch.MAX_TARGETS,
                "a ceiling below one step per target would truncate a legal batch");
    }

    private static BuildReleaseStep step(long sequence, UUID targetId, BuildReleaseStepKind kind, String detail) {
        return new BuildReleaseStep(
                sequence, TENANT, UUID.randomUUID(), targetId, kind, BuildReleaseStepStatus.SUCCEEDED, detail, NOW);
    }
}
