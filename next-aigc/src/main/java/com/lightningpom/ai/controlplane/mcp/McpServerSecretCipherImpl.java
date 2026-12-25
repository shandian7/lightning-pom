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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import java.nio.charset.StandardCharsets;

public final class McpServerSecretCipherImpl implements McpServerSecretCipher {

    private final AesGcmBox box;

    public McpServerSecretCipherImpl(CredentialKeyring keyring) {
        this.box = new AesGcmBox(keyring, "MCP server headers");
    }

    @Override
    public SealedSecret seal(TenantId tenant, String serverId, String headerJson) {
        return box.seal(headerJson.getBytes(StandardCharsets.UTF_8), aad(tenant, serverId));
    }

    @Override
    public String open(TenantId tenant, String serverId, SealedSecret secret) {
        return new String(box.openBytes(secret, aad(tenant, serverId)), StandardCharsets.UTF_8);
    }

    public static byte[] aad(TenantId tenant, String serverId) {
        return ("mcp-server/" + tenant.value() + "/" + serverId).getBytes(StandardCharsets.UTF_8);
    }
}
