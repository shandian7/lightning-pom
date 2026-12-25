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
package com.lightningpom.asset.infra.standalone.config;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.identity.infra.standalone.throttle.InMemoryLoginThrottle;
import com.lightningpom.platform.infra.standalone.abort.InMemoryCommandAbortStore;
import com.lightningpom.platform.infra.standalone.abort.InMemoryRunningCommandStore;
import com.lightningpom.platform.infra.standalone.transfer.InMemoryTransferLedger;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * The beans only the standalone delivery gets.
 *
 * <p>The guarantee worth testing is not that the beans exist - Boot wires them - but that they are the in-memory
 * implementations this delivery promises, and that a cluster build cannot reach them because the class is not on
 * its classpath at all.
 */
class StandaloneAdapterConfigurationTest {

    @Test
    void registersTheInMemoryAnswersThisDeliveryPromises() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.register(StandaloneAdapterConfiguration.class);
            context.refresh();

            assertTrue(context.getBean(LoginThrottle.class) instanceof InMemoryLoginThrottle);
            assertTrue(context.getBean(TransferLedger.class) instanceof InMemoryTransferLedger);
            assertTrue(context.getBean(CommandAbortStore.class) instanceof InMemoryCommandAbortStore);
            assertTrue(context.getBean(RunningCommandStore.class) instanceof InMemoryRunningCommandStore);
        }
    }

    @Test
    void yieldsToABeanTheDeploymentAlreadyDefined() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean("mine", LoginThrottle.class, () -> new InMemoryLoginThrottle());
            context.register(StandaloneAdapterConfiguration.class);
            context.refresh();

            assertTrue(context.getBeansOfType(LoginThrottle.class).size() == 1);
        }
    }
}
