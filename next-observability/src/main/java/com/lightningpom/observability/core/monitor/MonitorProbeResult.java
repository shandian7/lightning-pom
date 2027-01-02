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
package com.lightningpom.observability.core.monitor;

/** The outcome of one probe: a status, an optional numeric reading for the trend, and one display sentence. */
public record MonitorProbeResult(MonitorStatus status, Double value, String message) {

    public MonitorProbeResult {
        if (status == null) {
            status = MonitorStatus.DOWN;
        }
        if (message != null && message.length() > MonitorCheck.MAX_MESSAGE_CHARS) {
            message = message.substring(0, MonitorCheck.MAX_MESSAGE_CHARS);
        }
    }

    public static MonitorProbeResult up(Double value, String message) {
        return new MonitorProbeResult(MonitorStatus.UP, value, message);
    }

    public static MonitorProbeResult down(Double value, String message) {
        return new MonitorProbeResult(MonitorStatus.DOWN, value, message);
    }
}
