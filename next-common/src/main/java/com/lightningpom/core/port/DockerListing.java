package com.lightningpom.core.port;

import java.util.List;
import java.util.Objects;

/**
 * One listing and whether the machine stopped before it ran out of room.
 *
 * <p>The agent caps a list at a frame the session can carry; the cap is invisible unless it is reported, and an
 * operator who sees 500 of 1,500 containers with no note would reasonably conclude the machine runs 500. The flag
 * travels beside the rows rather than inside them because it describes the answer, not any container.
 */
public record DockerListing<T>(List<T> items, boolean truncated) {

    public DockerListing {
        Objects.requireNonNull(items, "items");
        items = List.copyOf(items);
    }

    /** An answer that was not cut. */
    public static <T> DockerListing<T> complete(List<T> items) {
        return new DockerListing<>(items, false);
    }
}
