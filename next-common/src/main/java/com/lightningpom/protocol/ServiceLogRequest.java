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
 * Frame 75: read a bounded tail of one service's logs, or clear them. The request is bounded at the frame
 * rather than at the agent: a caller that asks for a million lines would make the agent read its whole quota
 * to answer, and a clear with a tail is a request whose two halves disagree.
 */
public record ServiceLogRequest(String requestId, String serviceId, ServiceLogAction action, int tailLines) {

    public static final int MAX_TAIL_LINES = 2_000;

    public static final int DEFAULT_TAIL_LINES = 200;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public ServiceLogRequest {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(serviceId, "serviceId");
        if (!serviceId.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("serviceId must be a UUID");
        }
        Objects.requireNonNull(action, "action");
        switch (action) {
            case TAIL -> {
                if (tailLines < 1 || tailLines > MAX_TAIL_LINES) {
                    throw new IllegalArgumentException("tailLines must be between 1 and " + MAX_TAIL_LINES);
                }
            }
            case CLEAR -> {
                if (tailLines != 0) {
                    throw new IllegalArgumentException("a clear carries no tail");
                }
            }
        }
    }
}
