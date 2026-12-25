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

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.identity.infra.standalone.throttle.InMemoryLoginThrottle;
import com.lightningpom.platform.infra.standalone.abort.InMemoryCommandAbortStore;
import com.lightningpom.platform.infra.standalone.abort.InMemoryRunningCommandStore;
import com.lightningpom.platform.infra.standalone.transfer.InMemoryTransferLedger;
import org.springframework.context.annotation.Bean;

/**
 * Test fixture reproducing the standalone delivery's in-memory bean registration. The split distributed
 * these beans across the identity and asset configuration classes, so this test-scoped configuration keeps
 * the original "in-memory answers, yielded to any deployment-defined bean" contract checkable in isolation.
 */
public class StandaloneAdapterConfiguration {

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(LoginThrottle.class)
    public LoginThrottle inMemoryLoginThrottle() {
        return new InMemoryLoginThrottle();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(TransferLedger.class)
    public TransferLedger inMemoryTransferLedger() {
        return new InMemoryTransferLedger();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(CommandAbortStore.class)
    public CommandAbortStore inMemoryCommandAbortStore() {
        return new InMemoryCommandAbortStore();
    }

    @Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean(RunningCommandStore.class)
    public RunningCommandStore inMemoryRunningCommandStore() {
        return new InMemoryRunningCommandStore();
    }
}
