package com.lightningpom.identity.config;

import com.lightningpom.controlplane.crypto.CredentialEnvelopes;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.mcp.McpServerSecretCipher;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.usecase.RotateCredentialKeysUseCase;
import com.lightningpom.core.usecase.ViewCredentialKeyringUseCase;
import com.lightningpom.core.variable.TenantVariableCipher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The platform credential keyring and its rotation pass.
 *
 * <p>The rotation re-seals rows across every sealed table, so it runs in the service that owns the
 * {@link CredentialRotationStore} and the rotation guard row: the lock, the row reads, every replace and
 * the audit line share one local transaction. Running it from another service over HTTP would release
 * the guard lock after each call and allow a half-applied rotation to survive a failure.
 */
@Configuration(proxyBeanMethods = false)
public class CredentialRotationConfiguration {

    @Bean
    AssetSecretCipher assetSecretCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.AssetSecret(keyring);
    }

    @Bean
    DockerRegistryCipher dockerRegistryCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.DockerRegistry(keyring);
    }

    @Bean
    GitRepositoryCipher gitRepositoryCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.GitRepository(keyring);
    }

    @Bean
    BuildHookCipher buildHookCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.BuildHook(keyring);
    }

    @Bean
    AlertChannelCipher alertChannelCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.AlertChannel(keyring);
    }

    @Bean
    TenantVariableCipher tenantVariableCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.TenantVariable(keyring);
    }

    @Bean
    McpServerSecretCipher mcpServerSecretCipher(CredentialKeyring keyring) {
        return new CredentialEnvelopes.McpServer(keyring);
    }

    @Bean
    RotateCredentialKeysUseCase rotateCredentialKeysUseCase(
            CredentialRotationStore store,
            CredentialKeyring keyring,
            PlatformAdminStore admins,
            AssetSecretCipher assets,
            DockerRegistryCipher registries,
            GitRepositoryCipher repositories,
            BuildHookCipher hooks,
            AlertChannelCipher alertChannels,
            TenantVariableCipher tenantVariables,
            McpServerSecretCipher mcpServers,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RotateCredentialKeysUseCase(
                store,
                keyring,
                admins,
                assets,
                registries,
                repositories,
                hooks,
                alertChannels,
                tenantVariables,
                mcpServers,
                audit,
                unitOfWork,
                auditGaps);
    }

    @Bean
    ViewCredentialKeyringUseCase viewCredentialKeyringUseCase(
            CredentialKeyring keyring, CredentialRotationStore store, PlatformAdminStore admins) {
        return new ViewCredentialKeyringUseCase(keyring, store, admins);
    }
}
