package com.lightningpom.infra.standalone.config;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.LoginThrottle;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.infra.standalone.abort.InMemoryCommandAbortStore;
import com.lightningpom.infra.standalone.abort.InMemoryRunningCommandStore;
import com.lightningpom.infra.standalone.throttle.InMemoryLoginThrottle;
import com.lightningpom.infra.standalone.transfer.InMemoryTransferLedger;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;

/**
 * Default beans the standalone delivery gets because it is the standalone delivery.
 *
 * <p>This module is only on the classpath under the {@code standalone} Maven profile, so the clustered
 * build cannot wire an in-memory throttle even by mistake: the class is not there. Registering it
 * through Boot's auto-configuration is what keeps that guarantee without making the control plane's
 * assembly file import a class that half the builds do not have.
 */
@AutoConfiguration
@Profile("!cluster")
public class StandaloneAdapterConfiguration {

    @Bean
    @ConditionalOnMissingBean(LoginThrottle.class)
    LoginThrottle inMemoryLoginThrottle() {
        return new InMemoryLoginThrottle();
    }

    /**
     * Same reasoning as the throttle: one instance already holds every answer this table would have, and
     * the durable record of what moved is the audit chain, not a second store to keep in step. A restart
     * costs the ability to say "one is in flight right now", which is not worth a write per progress tick.
     */
    @Bean
    @ConditionalOnMissingBean(TransferLedger.class)
    TransferLedger inMemoryTransferLedger() {
        return new InMemoryTransferLedger();
    }

    /**
     * The same reasoning as the ledger above, narrowed on purpose: this store holds abort decisions, and a
     * standalone box is its own driver. It is registered so that both deliveries answer the conformance suite
     * the same way, not because one process needs a durable note to itself.
     */
    @Bean
    @ConditionalOnMissingBean(CommandAbortStore.class)
    CommandAbortStore inMemoryCommandAbortStore() {
        return new InMemoryCommandAbortStore();
    }

    /**
     * The running-command mirror on the same reasoning: one instance reads its own beats, and a restart that
     * forgets them is corrected by the next beat rather than leaving an operator with a stale answer.
     */
    @Bean
    @ConditionalOnMissingBean(RunningCommandStore.class)
    RunningCommandStore inMemoryRunningCommandStore() {
        return new InMemoryRunningCommandStore();
    }
}
