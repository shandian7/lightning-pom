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

import java.util.Objects;

/**
 * One constant service's liveness probe: a kind, a bounded target, an interval and a failure threshold.
 *
 * <p>The probe is opt-in and deliberately narrow. {@code TCP} connects to the loopback address and the service
 * port; {@code HTTP} sends one GET to the loopback address, the port and a path the operator chose, and accepts
 * 2xx/3xx. There is no arbitrary command and no custom script: a periodic shell would be a scheduler for
 * scripts, which the platform deliberately does not build.
 *
 * <p>A {@code NONE} probe normalizes its target away, so two definitions that differ only in fields nobody
 * reads are equal. That equality matters: the agent treats an identical definition as a no-op and must not
 * restart a healthy service because an unused port number changed.
 */
public record ServiceProbe(ServiceProbeKind kind, int port, String path, int intervalSeconds, int failureThreshold) {

    public static final int MIN_INTERVAL_SECONDS = 5;
    public static final int MAX_INTERVAL_SECONDS = 300;
    public static final int MIN_FAILURE_THRESHOLD = 1;
    public static final int MAX_FAILURE_THRESHOLD = 10;
    public static final int MAX_PATH_CHARS = 256;
    /** Fixed: a probe that holds a slot for longer than the shortest interval would stop being periodic. */
    public static final int TIMEOUT_MILLIS = 2_000;

    public ServiceProbe {
        Objects.requireNonNull(kind, "probe kind");
        if (kind == ServiceProbeKind.NONE) {
            port = 0;
            path = null;
            intervalSeconds = 30;
            failureThreshold = 3;
        } else {
            if (port < 1 || port > 65_535) {
                throw new IllegalArgumentException("probe port must be between 1 and 65535");
            }
            if (intervalSeconds < MIN_INTERVAL_SECONDS || intervalSeconds > MAX_INTERVAL_SECONDS) {
                throw new IllegalArgumentException(
                        "probe intervalSeconds must be " + MIN_INTERVAL_SECONDS + " to " + MAX_INTERVAL_SECONDS);
            }
            if (failureThreshold < MIN_FAILURE_THRESHOLD || failureThreshold > MAX_FAILURE_THRESHOLD) {
                throw new IllegalArgumentException(
                        "probe failureThreshold must be " + MIN_FAILURE_THRESHOLD + " to " + MAX_FAILURE_THRESHOLD);
            }
            if (kind == ServiceProbeKind.TCP) {
                if (path != null && !path.isBlank()) {
                    throw new IllegalArgumentException("a TCP probe has no path");
                }
                path = null;
            } else {
                if (path == null || !path.startsWith("/")) {
                    throw new IllegalArgumentException("an HTTP probe path must start with /");
                }
                if (path.length() > MAX_PATH_CHARS) {
                    throw new IllegalArgumentException(
                            "an HTTP probe path is at most " + MAX_PATH_CHARS + " characters");
                }
                WireText.requireNoControl(path, "probe path");
            }
        }
    }

    public static ServiceProbe none() {
        return new ServiceProbe(ServiceProbeKind.NONE, 0, null, 30, 3);
    }

    public static ServiceProbe tcp(int port, int intervalSeconds, int failureThreshold) {
        return new ServiceProbe(ServiceProbeKind.TCP, port, null, intervalSeconds, failureThreshold);
    }

    public static ServiceProbe http(int port, String path, int intervalSeconds, int failureThreshold) {
        return new ServiceProbe(ServiceProbeKind.HTTP, port, path, intervalSeconds, failureThreshold);
    }

    public boolean enabled() {
        return kind != ServiceProbeKind.NONE;
    }
}
