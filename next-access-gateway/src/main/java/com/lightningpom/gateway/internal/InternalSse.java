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
package com.lightningpom.gateway.internal;

import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.io.IOException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Sends one named event on an SSE emitter whose reader may already have gone. */
final class InternalSse {

    private InternalSse() {}

    static void send(ControlPlaneMetrics metrics, SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
            metrics.sseStream(true);
        } catch (IOException | IllegalStateException gone) {
            // The reader disconnected; the emitter's completion callback owns closing the upstream stream.
            metrics.sseStream(false);
        }
    }
}
