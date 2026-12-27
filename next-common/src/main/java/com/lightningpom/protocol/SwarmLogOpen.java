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
package com.lightningpom.protocol;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Asks one manager to stream one service's or task's logs.
 *
 * <p>The shape is the container log frame's, with the target widened from {@code containerId} to
 * ({@link SwarmLogTarget}, id): the tail/follow meaning, the closing frame and the cancel frame are the same
 * because the operator's actions are the same. The id becomes an engine path segment, so it is bounded before it
 * travels.
 *
 * <p>These frames start at 56, the numbers the public API contract left free once the read and write faces took
 * 48–55.
 */
public record SwarmLogOpen(String requestId, SwarmLogTarget target, String targetId, int tail, boolean follow) {

    public static final int MIN_TAIL = 1;
    public static final int MAX_TAIL = 1_000;

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");

    public SwarmLogOpen {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(targetId, "targetId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        requireTargetId(target, targetId);
        requireTail(tail);
    }

    /** The bound both ends apply before the id becomes an engine path segment. */
    public static String requireTargetId(SwarmLogTarget target, String targetId) {
        if (targetId == null || !ID.matcher(targetId).matches()) {
            throw new IllegalArgumentException(
                    "targetId is not a Swarm " + target.name().toLowerCase(Locale.ROOT) + " id: " + targetId);
        }
        return targetId;
    }

    /** The same tail bounds the container log frame applies; stated where the caller's input first arrives. */
    public static void requireTail(int tail) {
        if (tail < MIN_TAIL || tail > MAX_TAIL) {
            throw new IllegalArgumentException(
                    "tail must be between " + MIN_TAIL + " and " + MAX_TAIL + ", got " + tail);
        }
    }
}
