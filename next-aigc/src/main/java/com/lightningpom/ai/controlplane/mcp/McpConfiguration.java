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

import com.lightningpom.controlplane.mcp.McpClientService;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class McpConfiguration {

    @Bean
    McpClientService mcpClientService(
            McpClientStore clients, CredentialKeyring keyring, AuditRecorder audit, Clock clock) {
        return new McpClientService(clients, keyring, audit, clock);
    }

    @Bean
    McpSessionStore mcpSessionStore() {
        return new McpSessionStore();
    }

    @Bean
    McpServerSecretCipher mcpServerSecretCipher(CredentialKeyring keyring) {
        return new McpServerSecretCipherImpl(keyring);
    }

    @Bean
    McpToolSchemaPolicy mcpToolSchemaPolicy() {
        return new McpToolSchemaPolicy();
    }
}
