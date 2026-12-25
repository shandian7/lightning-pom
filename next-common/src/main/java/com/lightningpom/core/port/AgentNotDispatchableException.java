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
package com.lightningpom.core.port;

/**
 * The id names a roster row that is not a dispatchable machine - it is a build runner, which takes build
 * sessions and answers nothing else. Nothing was sent: the refusal is the answer, not a delivery
 * failure, so it is a conflict the caller can act on rather than the gateway-level error a session that
 * reached the wire would produce. The frame guard on the session keeps the same rule as defence in depth;
 * this layer answers first, with a reason instead of a protocol refusal.
 */
public class AgentNotDispatchableException extends IllegalStateException {

    public AgentNotDispatchableException(String message) {
        super(message);
    }
}
