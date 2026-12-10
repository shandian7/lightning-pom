package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.asset.AesGcmAssetSecretCipher;
import com.lightningpom.controlplane.asset.AssetCredentialKey;
import com.lightningpom.controlplane.asset.MinaSftpFileGateway;
import com.lightningpom.controlplane.asset.MinaSshProbe;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.asset.AssetFileGateway;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.asset.SshProbe;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildHookCipher;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.credential.CredentialRotationStore;
import com.lightningpom.core.docker.DockerRegistryCipher;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import com.lightningpom.core.terminal.TerminalTicketStore;
import com.lightningpom.core.usecase.CreateAssetUseCase;
import com.lightningpom.core.usecase.DeleteAssetUseCase;
import com.lightningpom.core.usecase.DeleteAssetWithTerminalsUseCase;
import com.lightningpom.core.usecase.GetAssetUseCase;
import com.lightningpom.core.usecase.ListAssetFilesUseCase;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ProbeAssetUseCase;
import com.lightningpom.core.usecase.ReadAssetFileUseCase;
import com.lightningpom.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.core.usecase.RotateCredentialKeysUseCase;
import com.lightningpom.core.usecase.UpdateAssetUseCase;
import com.lightningpom.core.usecase.ViewCredentialKeyringUseCase;
import com.lightningpom.core.usecase.WriteAssetFileUseCase;
import com.lightningpom.core.variable.TenantVariableCipher;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Asset wiring: the sealing key, the SSH probe, and the use cases that decide who may touch either.
 * The store itself lives with the other JDBC adapters in {@code PersistenceConfiguration}.
 */
@Configuration(proxyBeanMethods = false)
public class AssetConfiguration {

    /**
     * Resolved once so the asset and registry ciphers share one key. Standalone may create the key file on
     * first boot; two beans each asking for a file that does not exist yet would each generate one.
     */
    @Bean
    CredentialKeyring credentialKeyring(
            Environment environment,
            @Value("${lightningpom.asset.credential-key:}") String configured,
            @Value("${lightningpom.asset.credential-key-file:}") String keyFile,
            @Value("${lightningpom.asset.credential-key-version:1}") int version,
            @Value("${lightningpom.asset.credential-key-previous:}") String previous,
            @Value("${spring.datasource.url:}") String datasourceUrl) {
        if (version < 1) {
            throw new IllegalStateException("lightningpom.asset.credential-key-version must be at least 1");
        }
        byte[] active = AssetCredentialKey.resolve(environment, configured, keyFile, datasourceUrl);
        Map<Integer, byte[]> keys = new LinkedHashMap<>();
        keys.put(version, active);
        for (String entry : previous.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int split = trimmed.indexOf(':');
            if (split <= 0) {
                throw new IllegalStateException(
                        "lightningpom.asset.credential-key-previous entries are version:base64, got " + trimmed);
            }
            int oldVersion = Integer.parseInt(trimmed.substring(0, split));
            if (oldVersion < 1 || oldVersion >= version) {
                throw new IllegalStateException("a previous key version must be positive and below the active"
                        + " version " + version + ", got " + oldVersion);
            }
            keys.put(oldVersion, Base64.getDecoder().decode(trimmed.substring(split + 1)));
        }
        return new CredentialKeyring(keys, version);
    }

    @Bean
    AssetSecretCipher assetSecretCipher(CredentialKeyring keyring) {
        return new AesGcmAssetSecretCipher(keyring);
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
            com.lightningpom.core.mcp.McpServerSecretCipher mcpServers,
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

    @Bean
    SshProbe sshProbe() {
        return new MinaSshProbe();
    }

    @Bean
    MinaSftpFileGateway assetFileGateway(
            @Value("${lightningpom.asset.files.max-concurrent-archives:2}") int maxConcurrentArchives,
            @Value("${lightningpom.asset.files.staging-max-bytes:1073741824}") long stagingMaxBytes) {
        return new MinaSftpFileGateway(maxConcurrentArchives, stagingMaxBytes);
    }

    @Bean
    ListAssetFilesUseCase listAssetFilesUseCase(AssetStore assets, AssetSecretCipher cipher, AssetFileGateway files) {
        return new ListAssetFilesUseCase(assets, cipher, files);
    }

    @Bean
    ReadAssetFileUseCase readAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ReadAssetFileUseCase(assets, cipher, files, audit, unitOfWork, auditGaps);
    }

    @Bean
    WriteAssetFileUseCase writeAssetFileUseCase(
            AssetStore assets,
            AssetSecretCipher cipher,
            AssetFileGateway files,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new WriteAssetFileUseCase(assets, cipher, files, audit, unitOfWork, auditGaps);
    }

    @Bean
    CreateAssetUseCase createAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateAssetUseCase(assets, cipher, audit, unitOfWork);
    }

    @Bean
    UpdateAssetUseCase updateAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new UpdateAssetUseCase(assets, cipher, audit, unitOfWork);
    }

    @Bean
    DeleteAssetUseCase deleteAssetUseCase(AssetStore assets, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteAssetUseCase(assets, audit, unitOfWork);
    }

    /**
     * The delete and the terminals it closes are one act: the row goes first, the shells follow, and the route
     * that asks for it reaches neither the store nor the terminal registry.
     */
    @Bean
    DeleteAssetWithTerminalsUseCase deleteAssetWithTerminalsUseCase(
            DeleteAssetUseCase deleteAsset, TerminalSessionCloser terminals, TerminalTicketStore tickets) {
        return new DeleteAssetWithTerminalsUseCase(deleteAsset, terminals, tickets);
    }

    @Bean
    ListAssetsUseCase listAssetsUseCase(AssetStore assets) {
        return new ListAssetsUseCase(assets);
    }

    @Bean
    GetAssetUseCase getAssetUseCase(AssetStore assets) {
        return new GetAssetUseCase(assets);
    }

    @Bean
    ProbeAssetUseCase probeAssetUseCase(
            AssetStore assets, AssetSecretCipher cipher, SshProbe probe, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new ProbeAssetUseCase(assets, cipher, probe, audit, unitOfWork);
    }

    /**
     * The reset also drops the asset's idle SFTP sessions: the gateway owns the pool, so the use case states
     * the invalidation through the profile it implements and the adapter decides what dropping means.
     */
    @Bean
    ResetAssetHostKeyUseCase resetAssetHostKeyUseCase(
            AssetStore assets, AuditRecorder audit, UnitOfWork unitOfWork, MinaSftpFileGateway sessions) {
        return new ResetAssetHostKeyUseCase(assets, audit, unitOfWork, sessions);
    }
}
