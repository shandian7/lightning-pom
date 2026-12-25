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

import java.util.List;
import java.util.Objects;

/**
 * The control plane's answer to one {@link StageActivity}: it read the report, it resolved this many of the
 * named stages, the machine is (or is not) idle, and these stage runs have just been told to stop.
 *
 * <p>{@code idle} is the confirmation the empty report waits for. It is not the same as "no stages": it says
 * the platform has recorded that this machine holds nothing, so a later silence is the platform's problem to
 * explain rather than an ambiguity about what the machine was doing. {@code stopRequested} names stage runs a
 * stop frame was just sent for, so the runner can expect its own {@link StageExitAck} to follow.
 */
public record StageActivityAck(
        String activityId, int reported, int confirmed, boolean idle, List<String> stopRequested) {

    public StageActivityAck {
        Objects.requireNonNull(activityId, "activityId");
        if (activityId.isBlank()) {
            throw new IllegalArgumentException("activityId must not be blank");
        }
        if (reported < 0 || confirmed < 0 || confirmed > reported) {
            throw new IllegalArgumentException("confirmed must be between 0 and reported");
        }
        stopRequested = stopRequested == null ? List.of() : List.copyOf(stopRequested);
    }
}
