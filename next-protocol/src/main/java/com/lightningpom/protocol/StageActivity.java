package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * One machine's own inventory of the stages it is still executing, sent after the handshake and then with
 * every heartbeat.
 *
 * <p>The control plane already asks on its side: a reconnect re-sends every cancellation it still has on
 * file. That query can only name work the platform remembers. This frame is the other direction - the
 * machine says what it is actually running - and it is the only way to learn about a process the platform
 * has already written off, which is precisely the case a recovery leaves behind.
 *
 * <p>An empty list is a report, not a silence: {@code stages: []} says the machine holds nothing, and the
 * {@link StageActivityAck} that answers it confirms the platform read that. A machine that never sends the
 * frame and a machine that sends an empty one are different facts, and the second one is the only one that
 * can be depended on.
 *
 * <p>{@code activityId} correlates the acknowledgement. It is minted per frame so a late ack cannot be read
 * as the answer to a later report.
 */
public record StageActivity(String activityId, List<StageActivityEntry> stages) {

    /** A report larger than this is not a machine running work; it is a peer misbehaving. */
    public static final int MAX_STAGES = 100;

    public StageActivity {
        Objects.requireNonNull(activityId, "activityId");
        if (activityId.isBlank()) {
            throw new IllegalArgumentException("activityId must not be blank");
        }
        WireText.requireWellFormed(activityId, "activityId");
        stages = stages == null ? List.of() : List.copyOf(stages);
        if (stages.size() > MAX_STAGES) {
            throw new IllegalArgumentException("a stage activity report carries at most " + MAX_STAGES + " stages");
        }
    }
}
