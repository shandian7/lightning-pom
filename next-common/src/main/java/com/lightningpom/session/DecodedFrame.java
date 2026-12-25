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
package com.lightningpom.session;

import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ProtocolVersion;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

/**
 * A decoded frame. The body stays a tree until a caller names the type it expects, which keeps the
 * codec free of a message registry that would have to change on every new record.
 */
public record DecodedFrame(ProtocolVersion version, MsgType type, long seq, Instant issuedAt, JsonNode body) {

    public boolean hasBody() {
        return body != null && !body.isNull();
    }
}
