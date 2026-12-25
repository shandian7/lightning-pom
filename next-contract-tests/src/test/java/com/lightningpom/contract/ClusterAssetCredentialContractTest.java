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
package com.lightningpom.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.AssetOperationsApplication;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.ProbeOutcome;
import com.lightningpom.asset.core.asset.ProbeResult;
import com.lightningpom.asset.core.asset.SshProbe;
import com.lightningpom.asset.core.usecase.ProbeAssetUseCase;
import com.lightningpom.asset.core.usecase.ResetAssetHostKeyUseCase;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.Asset;
import com.lightningpom.core.asset.AssetAuthType;
import com.lightningpom.core.asset.AssetCredentials;
import com.lightningpom.core.asset.AssetSecretCipher;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * The asset credential contract across two asset-operations service instances on one database.
 *
 * <p>A host-key pin is a security decision recorded once and enforced everywhere: whichever instance
 * happens to answer the next probe must honour a pin written by the other, and a reset filed through
 * either instance must clear it for both. The pin lives in the shared row, so this slice exercises that
 * through the real use cases on both instances with the only seam replaced being the SSH connection
 * itself - which is where the pin comparison belongs anyway.
 */
@Tag("cluster-delivery")
class ClusterAssetCredentialContractTest {

    private static final String TEST_CREDENTIAL_KEY = Base64.getEncoder().encodeToString(new byte[32]);

    @TempDir
    static Path work;

    private static ConfigurableApplicationContext instanceA;
    private static ConfigurableApplicationContext instanceB;

    @BeforeAll
    static void startTwoInstances() {
        Path database = work.resolve("cluster-asset-credential.db");
        instanceA = startInstance(database);
        try {
            instanceB = startInstance(database);
        } catch (RuntimeException secondFailed) {
            instanceA.close();
            throw secondFailed;
        }
    }

    @AfterAll
    static void stopTwoInstances() {
        try {
            if (instanceB != null) {
                instanceB.close();
            }
        } finally {
            if (instanceA != null) {
                instanceA.close();
            }
        }
    }

    @Test
    void aPinWrittenByOneInstanceIsEnforcedByTheOtherAndAResetClearsItForBoth() {
        TenantId tenant = new TenantId(UUID.randomUUID());
        Principal caller = new Principal(UUID.randomUUID().toString(), tenant, Set.of(Role.OWNER));
        SharedProbe.presented = "SHA-256:first-contact";
        Instant now = Instant.now();

        Asset created = new Asset(
                UUID.randomUUID(),
                tenant,
                "cluster-asset",
                "10.0.0.7",
                22,
                "ops",
                AssetAuthType.PASSWORD,
                // The envelope must be readable by this deployment's key, so the test seals through the
                // same cipher the probe will open with rather than inventing an opaque string.
                instanceA.getBean(AssetSecretCipher.class).seal(new AssetCredentials("asset-password", null, null)),
                null,
                "cluster contract",
                now,
                caller.id(),
                now,
                caller.id());
        instanceA.getBean(AssetStore.class).create(created);

        ProbeOutcome second = instanceB.getBean(ProbeAssetUseCase.class).probe(caller, created.id(), now);
        assertTrue(second.pinnedNow(), "the first probe through instance B pins the key");

        Asset seenByA =
                instanceA.getBean(AssetStore.class).find(tenant, created.id()).orElseThrow();
        assertEquals("SHA-256:first-contact", seenByA.hostKeyFingerprint(), "the pin wrote to the shared row");

        SharedProbe.presented = "SHA-256:rotated-underneath";
        assertThrows(
                HostKeyChangedException.class,
                () -> instanceA.getBean(ProbeAssetUseCase.class).probe(caller, created.id(), now),
                "the pin instance B wrote is enforced by instance A, not just by its author");

        assertTrue(
                instanceB.getBean(ResetAssetHostKeyUseCase.class).reset(caller, created.id(), now),
                "a pinned row resets");
        assertNull(
                instanceA
                        .getBean(AssetStore.class)
                        .find(tenant, created.id())
                        .orElseThrow()
                        .hostKeyFingerprint(),
                "the reset filed through instance B cleared the pin for instance A too");

        assertTrue(
                instanceA
                        .getBean(ProbeAssetUseCase.class)
                        .probe(caller, created.id(), now)
                        .pinnedNow(),
                "after the reset the first contact pins again on the presented key");
    }

    /** The only replaced seam; both contexts share one instance so a flip is seen by whichever answers. */
    @Configuration(proxyBeanMethods = false)
    static class FakeProbeConfiguration {

        @Bean
        @Primary
        SshProbe sshProbe() {
            return new SharedProbe();
        }
    }

    private static final class SharedProbe implements SshProbe {

        private static volatile String presented = "SHA-256:first-contact";

        @Override
        public ProbeResult probe(Asset asset, AssetCredentials credentials) {
            if (asset.hostKeyFingerprint() != null
                    && !asset.hostKeyFingerprint().equals(presented)) {
                throw new HostKeyChangedException(asset.hostKeyFingerprint(), presented);
            }
            return new ProbeResult(presented);
        }
    }

    private static ConfigurableApplicationContext startInstance(Path database) {
        return new SpringApplicationBuilder(AssetOperationsApplication.class, FakeProbeConfiguration.class)
                .profiles("cluster")
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=jdbc:sqlite:" + database,
                        "--spring.datasource.driver-class-name=org.sqlite.JDBC",
                        "--spring.datasource.hikari.maximum-pool-size=1",
                        "--spring.datasource.hikari.connection-init-sql=PRAGMA journal_mode=WAL",
                        "--spring.datasource.hikari.data-source-properties.busy_timeout=10000",
                        "--spring.config.import=",
                        "--spring.main.allow-bean-definition-overriding=true",
                        "--spring.cloud.nacos.config.enabled=false",
                        "--spring.cloud.nacos.discovery.enabled=false",
                        "--lightningpom.agent.cluster.instance-id=asset-cluster",
                        "--lightningpom.asset.credential-key=" + TEST_CREDENTIAL_KEY,
                        "--lightningpom.security.bootstrap-admin-login=cluster_admin",
                        "--lightningpom.security.bootstrap-admin-password=cluster-operator-secret",
                        "--lightningpom.audit.anchoring=explicitly-disabled",
                        "--lightningpom.internal.token=cluster-test-token",
                        "--logging.level.root=WARN");
    }
}
