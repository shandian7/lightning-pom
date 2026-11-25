package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The activity-report pair as a contract: what a runner may say it is running, and what the platform owes back.
 *
 * <p>Two shapes here carry the weight. The empty report has to be constructible - it is the only way a machine
 * can say "nothing, and I mean it", and a frame that refused emptiness would leave silence and idleness
 * indistinguishable. The cancellation identity is all-or-nothing: three of the four fields is a report that
 * cannot be matched to a stage, and the platform would either guess or drop it.
 */
class StageActivityProtocolTest {

    private static final String RUN = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";
    private static final String STAGE = "7a1b2c3d-4e5f-4a6b-8c9d-0e1f2a3b4c5d";
    private static final String TOKEN = "ack-token-1";

    @Test
    void anEmptyReportIsAFactRatherThanAnAbsence() {
        StageActivity activity = new StageActivity("activity-1", List.of());

        assertTrue(activity.stages().isEmpty());
        assertThrows(
                UnsupportedOperationException.class,
                () -> activity.stages().add(StageActivityEntry.of(StageActivityKind.BUILD, RUN)));
    }

    @Test
    void anIdentitylessEntryNamesTheTargetThePlatformDispatched() {
        StageActivityEntry entry = StageActivityEntry.of(StageActivityKind.BUILD, RUN);

        assertEquals(StageActivityKind.BUILD, entry.kind());
        assertEquals(RUN, entry.targetId());
        assertEquals(null, entry.runId());
        assertEquals(null, entry.stageRunId());
        assertEquals(null, entry.attempt());
        assertEquals(null, entry.ackToken());
    }

    @Test
    void theCancellationIdentityTravelsWholeOrNotAtAll() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new StageActivityEntry(StageActivityKind.BUILD, RUN, RUN, null, 1, TOKEN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new StageActivityEntry(StageActivityKind.BUILD, RUN, RUN, STAGE, null, TOKEN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new StageActivityEntry(StageActivityKind.BUILD, RUN, RUN, STAGE, 1, null));

        StageActivityEntry complete = new StageActivityEntry(StageActivityKind.BUILD, RUN, RUN, STAGE, 2, TOKEN);
        assertEquals(2, complete.attempt());
        assertEquals(TOKEN, complete.ackToken());
    }

    @Test
    void anAttemptStartsAtOne() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new StageActivityEntry(StageActivityKind.SCRIPT, RUN, RUN, STAGE, 0, TOKEN));
    }

    @Test
    void aReportIsBoundedAndWellFormed() {
        List<StageActivityEntry> tooMany = IntStream.range(0, StageActivity.MAX_STAGES + 1)
                .mapToObj(index -> StageActivityEntry.of(StageActivityKind.BUILD, "build-" + index))
                .toList();
        assertThrows(IllegalArgumentException.class, () -> new StageActivity("activity-1", tooMany));
        assertThrows(IllegalArgumentException.class, () -> new StageActivity(" ", List.of()));
        assertThrows(IllegalArgumentException.class, () -> StageActivityEntry.of(StageActivityKind.BUILD, " "));
    }

    @Test
    void theAcknowledgementSaysWhetherTheMachineIsIdle() {
        StageActivityAck idle = new StageActivityAck("activity-1", 0, 0, true, List.of());
        assertTrue(idle.idle());
        assertTrue(idle.stopRequested().isEmpty());

        StageActivityAck stopped = new StageActivityAck("activity-1", 2, 2, false, List.of(STAGE));
        assertFalse(stopped.idle());
        assertEquals(List.of(STAGE), stopped.stopRequested());

        assertThrows(IllegalArgumentException.class, () -> new StageActivityAck("activity-1", 1, 2, false, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new StageActivityAck("activity-1", -1, 0, true, List.of()));
    }
}
