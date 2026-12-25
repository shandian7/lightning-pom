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

/**
 * First frame an agent sends after opening its outbound session. The public key is the raw Ed25519
 * subject public key; the server never receives a password or a long-lived token.
 */
public record Hello(
        ProtocolVersion protocolVersion,
        String agentName,
        OpaqueBytes publicKey,
        String agentVersion,
        List<String> capabilities) {

    public Hello {
        capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
    }
}
