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
