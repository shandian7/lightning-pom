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
package com.lightningpom.platform.config;

import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabelStore;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.AssetStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.docker.DockerRegistryStore;
import com.lightningpom.core.enroll.EnrollmentCodeStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.script.ScriptTriggerStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.core.system.UsageStatsStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.abort.JdbcCommandAbortStore;
import com.lightningpom.platform.infra.jdbc.abort.JdbcRunningCommandStore;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentLabelStore;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.platform.infra.jdbc.alert.JdbcAlertChannelStore;
import com.lightningpom.platform.infra.jdbc.asset.JdbcAssetStore;
import com.lightningpom.platform.infra.jdbc.build.JdbcBuildRunStore;
import com.lightningpom.platform.infra.jdbc.docker.JdbcDockerRegistryStore;
import com.lightningpom.platform.infra.jdbc.enroll.JdbcEnrollmentCodeStore;
import com.lightningpom.platform.infra.jdbc.identity.JdbcTenantStore;
import com.lightningpom.platform.infra.jdbc.identity.JdbcUserStore;
import com.lightningpom.platform.infra.jdbc.identity.rbac.JdbcPermissionResolver;
import com.lightningpom.platform.infra.jdbc.rbac.JdbcPlatformAdminStore;
import com.lightningpom.platform.infra.jdbc.script.JdbcScriptTriggerStore;
import com.lightningpom.platform.infra.jdbc.service.JdbcServiceRuntimeStore;
import com.lightningpom.platform.infra.jdbc.system.JdbcUsageStatsStore;
import com.lightningpom.platform.infra.jdbc.transfer.JdbcTransferLedger;
import com.lightningpom.platform.infra.standalone.abort.InMemoryCommandAbortStore;
import com.lightningpom.platform.infra.standalone.abort.InMemoryRunningCommandStore;
import com.lightningpom.platform.infra.standalone.transfer.InMemoryTransferLedger;
import java.util.HashSet;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The stores more than one service reads, as the shared kernel answers them.
 *
 * <p>The agent roster, the transfer ledger, the abort decisions and the running-command mirror are rows
 * the whole platform reads: the access gateway answers "is this machine still managed" while it holds the
 * socket, the observability service counts the fleet, and the asset service writes the rows. They live in
 * one schema and one deployment reads them directly, so the adapters that speak that schema live here
 * rather than in whichever service happens to write the row.
 *
 * <p>The clustered delivery reads the shared table because the question is shared: an operator asking
 * "is anything moving to that machine" gets the same answer at either instance. What the shared rows do
 * <em>not</em> buy is the ability to resume a transfer from here - the session belongs to whichever
 * instance holds the socket, and the cancel path says so rather than pretending. The standalone default is
 * the in-memory adapter, so a single box answers from its own memory.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SharedStoreConfiguration {

    /** The roster of managed machines, whoever asks for it. */
    @Bean
    @ConditionalOnMissingBean
    AgentStore agentStore(JdbcTemplate jdbc) {
        return new JdbcAgentStore(jdbc);
    }

    /**
     * The accounts, read by whoever answers an operator: the login service writes them and the platform's
     * own pages count them. The table is global rather than tenant-scoped, so it is one of the shared
     * tables every service reads directly.
     */
    @Bean
    @ConditionalOnMissingBean
    UserStore userStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        return new JdbcUserStore(jdbc, transactionManager);
    }

    /** The usage timeline the operations page reads, written by the audit trail's own service. */
    @Bean
    @ConditionalOnMissingBean
    UsageStatsStore usageStatsStore(JdbcTemplate jdbc) {
        return new JdbcUsageStatsStore(jdbc);
    }

    /**
     * The bytes the peer has acknowledged, offered to the ledger. Both the service that owns the transfer
     * rows and the one that watches the transfer speak to the same watch, so the number the console reads
     * is the number the transfer was actually moved by.
     */
    @Bean
    @ConditionalOnMissingBean
    ProgressWatch progressWatch(TransferLedger ledger) {
        return new ProgressWatch(ledger);
    }

    /**
     * The build runs, read by the service that watches a machine's work and by the service that owns the
     * build. The rows are one table and one deployment reads them, so the adapter that speaks them lives
     * with the other shared ones.
     */
    @Bean
    @ConditionalOnMissingBean
    BuildRunStore buildRunStore(JdbcTemplate jdbc) {
        return new JdbcBuildRunStore(jdbc);
    }

    /**
     * The enrollment codes: the one-time codes a machine is given before it holds a key. The service that
     * redeems them and the service that mints them are different, and the redemption is the one that
     * writes.
     */
    @Bean
    @ConditionalOnMissingBean
    EnrollmentCodeStore enrollmentCodeStore(JdbcTemplate jdbc) {
        return new JdbcEnrollmentCodeStore(jdbc);
    }

    /** The script triggers a forge calls; running one is this service's, reading them the same shared table. */
    @Bean
    @ConditionalOnMissingBean
    ScriptTriggerStore scriptTriggerStore(JdbcTemplate jdbc) {
        return new JdbcScriptTriggerStore(jdbc);
    }

    /** Who holds the platform administrator role; tenant creation and rotation ask this before they act. */
    @Bean
    @ConditionalOnMissingBean
    PlatformAdminStore platformAdminStore(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new JdbcPlatformAdminStore(jdbc, transactions);
    }

    /** The machines themselves: a pipeline stage names one as its target, so validation reads the same roster. */
    @Bean
    @ConditionalOnMissingBean
    AssetStore assetStore(JdbcTemplate jdbc) {
        return new JdbcAssetStore(jdbc);
    }

    /**
     * The alert channel rows: a pipeline stage names one to notify, so validating a pipeline definition has to
     * read them - the same shared-table adapter the alerting side writes with.
     */
    @Bean
    @ConditionalOnMissingBean
    AlertChannelStore alertChannelStore(JdbcTemplate jdbc) {
        return new JdbcAlertChannelStore(jdbc);
    }

    /** The managed services' runtime rows, read by the alerting side as well as by the service that writes them. */
    @Bean
    @ConditionalOnMissingBean
    ServiceRuntimeStore serviceRuntimeStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcServiceRuntimeStore(jdbc, vendor);
    }

    /**
     * The docker registry rows: a build reads one to pull its base image, so the store is shared runtime rather
     * than asset-operations' private adapter - the table is the same one either way.
     */
    @Bean
    @ConditionalOnMissingBean
    DockerRegistryStore dockerRegistryStore(JdbcTemplate jdbc) {
        return new JdbcDockerRegistryStore(jdbc);
    }

    /** The labels an operator puts on a machine, read by whoever shows the fleet. */
    @Bean
    @ConditionalOnMissingBean
    AgentLabelStore agentLabelStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcAgentLabelStore(jdbc, vendor == DatabaseVendor.MYSQL);
    }

    /** The clustered delivery's ledger, read from the shared table. */
    @Bean
    @Profile("cluster")
    TransferLedger jdbcTransferLedger(JdbcTemplate jdbc) {
        return new JdbcTransferLedger(jdbc);
    }

    /**
     * Filed instructions are shared for the same reason transfer rows are: the instance that answers an
     * operator is not the one that holds the session. Nothing here pretends the row is a delivery - the
     * agent session's heartbeat consumer reads it and sends the frame; this bean only makes that decision
     * visible to every instance.
     */
    @Bean
    @Profile("cluster")
    CommandAbortStore jdbcCommandAbortStore(JdbcTemplate jdbc) {
        return new JdbcCommandAbortStore(jdbc);
    }

    /**
     * The mirror exists so a second instance can answer the question the holding instance is the only one
     * able to ask. Reading it from the shared table is the whole delivery of that promise.
     */
    @Bean
    @Profile("cluster")
    RunningCommandStore jdbcRunningCommandStore(JdbcTemplate jdbc) {
        return new JdbcRunningCommandStore(jdbc);
    }

    /**
     * Same reasoning as the throttle: one instance already holds every answer this table would have, and
     * the durable record of what moved is the audit chain, not a second store to keep in step.
     */
    @Bean
    @ConditionalOnMissingBean(TransferLedger.class)
    TransferLedger inMemoryTransferLedger() {
        return new InMemoryTransferLedger();
    }

    /**
     * The same reasoning as the ledger above, narrowed on purpose: this store holds abort decisions, and a
     * standalone box is its own driver.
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

    /**
     * The tenant registry, same JDBC store for both deliveries. It was a table with no writer until a
     * deployment needed a second tenant; see {@code CreateTenantUseCase} for why that has to exist before
     * membership and selection mean anything.
     */
    @Bean
    @ConditionalOnMissingBean
    TenantStore tenantStore(JdbcTemplate jdbc) {
        return new JdbcTenantStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    PermissionResolver permissionResolver(JdbcTemplate jdbc, Environment environment) {
        JdbcPermissionResolver delegate = new JdbcPermissionResolver(jdbc);
        if (Boolean.parseBoolean(environment.getProperty("lightningpom.pipeline.enabled", "true"))) {
            return delegate;
        }
        return new PermissionResolver() {
            @Override
            public PermissionSnapshot resolve(TenantId tenant, String userId) {
                PermissionSnapshot snapshot = delegate.resolve(tenant, userId);
                Set<Action> actions = new HashSet<>(snapshot.actions());
                actions.remove(Action.READ_PIPELINES);
                actions.remove(Action.READ_PIPELINE_DETAILS);
                actions.remove(Action.MANAGE_PIPELINES);
                // The remaining pipeline actions have no menu of their own, so removing the page hides the
                // buttons but not the API. Close the server-side surface too: a flag that only hides a tab
                // is not a flag.
                actions.remove(Action.RUN_PIPELINES);
                actions.remove(Action.CANCEL_PIPELINES);
                actions.remove(Action.APPROVE_PIPELINES);
                actions.remove(Action.MANAGE_PIPELINE_TRIGGERS);
                actions.remove(Action.MANAGE_PIPELINE_CHAINS);
                actions.remove(Action.MANAGE_PIPELINE_GRANTS);
                actions.remove(Action.MANAGE_PIPELINE_TEMPLATES);
                actions.remove(Action.MANAGE_PIPELINE_QUOTA);
                Set<String> menus = new HashSet<>(snapshot.menus());
                Set<String> buttons = new HashSet<>(snapshot.buttons());
                menus.remove("pipelines");
                buttons.removeIf(code -> code.startsWith("pipelines."));
                return new PermissionSnapshot(
                        actions, menus, buttons, snapshot.scopes(), snapshot.platformAdmin(), snapshot.roles());
            }

            @Override
            public boolean isManaged(TenantId tenant, String userId) {
                return delegate.isManaged(tenant, userId);
            }
        };
    }
}
