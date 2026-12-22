package com.lightningpom.asset.infra.standalone.config;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.identity.core.port.LoginThrottle;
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
