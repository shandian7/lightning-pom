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
package com.lightningpom.asset.controlplane.config;

import com.lightningpom.asset.config.AssetOperationsConfiguration;
import com.lightningpom.platform.controlplane.config.DeploymentWarningsConfiguration;
import com.lightningpom.platform.controlplane.config.SpaShellConfiguration;
import com.lightningpom.platform.controlplane.config.TimeConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Wires the use cases to their adapters by hand rather than by annotation on the classes, so the core stays
 * free of a container and the assembly graph is readable in one place.
 *
 * <p>The wiring itself lives with its domain - {@link AssetOperationsConfiguration} for the stores and
 * adapters, {@link AssetTransferOperationsConfiguration} for the agent byte pulls, {@link AssetConfiguration}
 * for the machines, {@link TransferConfiguration} for the bytes in motion, {@link ServiceConfiguration} for
 * supervised services, {@link TerminalConfiguration} for terminals, {@link DockerConfiguration} for containers,
 * {@link ScriptConfiguration} for scripts and commands, and {@link AgentUpgradeConfiguration} for the signed
 * upgrades - and this root imports every configuration class this service owns so there is exactly one entry a
 * reader (or a delivery assertion) walks in through.
 *
 * <p>The list is complete for this service on purpose. Spring also finds these classes through component scan
 * (they are {@code @Configuration} classes and this package sits below the application class), so the import is
 * not what makes them beans; it is what makes the entry point answer "what is in this application" without a
 * scan. The two exceptions are by shape, not by choice: this class cannot import itself, and the error
 * contract handlers are a {@code @Component} rather than a configuration class.
 *
 * <p>The other services' configuration classes are deliberately absent: each one is imported by the service
 * that owns it, and this service reaches them over their own contracts rather than by importing their beans.
 *
 * <p>Bean names are the wiring contract and did not move with their methods: a bean is found by the name it has
 * always had, not by the file it happens to live in this week.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    AssetOperationsConfiguration.class,
    AssetTransferOperationsConfiguration.class,
    AgentUpgradeConfiguration.class,
    AgentUpgradeObserverConfiguration.class,
    AssetConfiguration.class,
    DeploymentWarningsConfiguration.class,
    DockerConfiguration.class,
    ScriptConfiguration.class,
    ServiceConfiguration.class,
    SpaShellConfiguration.class,
    TerminalConfiguration.class,
    TerminalWebSocketConfiguration.class,
    TimeConfiguration.class,
    TransferConfiguration.class
})
public class ControlPlaneConfiguration {}
