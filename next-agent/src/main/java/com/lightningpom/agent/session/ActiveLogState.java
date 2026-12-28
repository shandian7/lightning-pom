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
package com.lightningpom.agent.session;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** One live stream: the cancel flag the engine polls, the chunk counter and whether sending already failed. */
final class ActiveLogState {

    final String requestId;
    final AtomicBoolean cancelled = new AtomicBoolean();
    final AtomicLong sequence = new AtomicLong();
    volatile boolean sendFailed;

    /** The session that opened this stream ended; there is nobody left to answer, so no close frame. */
    volatile boolean ended;

    ActiveLogState(String requestId) {
        this.requestId = requestId;
    }
}
