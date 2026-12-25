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
package com.lightningpom.observability.config;

import com.lightningpom.client.execution.RemoteCommandGateway;
import com.lightningpom.controlplane.crypto.AesGcmAlertChannelCipher;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.alert.AlertLeaseStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.core.usecase.ListAgentsUseCase;
import com.lightningpom.core.usecase.RevokeAgentUseCase;
import com.lightningpom.observability.client.AgentSessionHandler;
import com.lightningpom.observability.client.BuildConfigStore;
import com.lightningpom.observability.client.BuildReleaseStore;
import com.lightningpom.observability.client.SystemSettingsService;
import com.lightningpom.observability.controlplane.alert.AlertOutboundPolicy;
import com.lightningpom.observability.controlplane.alert.DefaultAlertChannelSender;
import com.lightningpom.observability.controlplane.alert.EmailAlertSender;
import com.lightningpom.observability.controlplane.alert.HostResolver;
import com.lightningpom.observability.controlplane.alert.SocketWebhookHttpClient;
import com.lightningpom.observability.controlplane.alert.WebhookAlertSender;
import com.lightningpom.observability.controlplane.alert.WebhookHttpClient;
import com.lightningpom.observability.controlplane.application.AlertEvaluationScheduler;
import com.lightningpom.observability.controlplane.application.MetricHistoryCleanupScheduler;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;
import com.lightningpom.observability.core.alert.AlertRuleOwners;
import com.lightningpom.observability.core.alert.AlertRuleStore;
import com.lightningpom.observability.core.alert.AlertSnapshotBuilder;
import com.lightningpom.observability.core.alert.AlertStateStore;
import com.lightningpom.observability.core.port.MetricHistoryStore;
import com.lightningpom.observability.core.usecase.CreateAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.CreateAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.DeleteAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.DeleteAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.DeliverAlertsUseCase;
import com.lightningpom.observability.core.usecase.EvaluateAlertsUseCase;
import com.lightningpom.observability.core.usecase.ListAlertChannelsUseCase;
import com.lightningpom.observability.core.usecase.ListAlertDeliveriesUseCase;
import com.lightningpom.observability.core.usecase.ListAlertEventsUseCase;
import com.lightningpom.observability.core.usecase.ListAlertRulesUseCase;
import com.lightningpom.observability.core.usecase.PreviewAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.ReadAlertSummaryUseCase;
import com.lightningpom.observability.core.usecase.ReadMetricHistoryUseCase;
import com.lightningpom.observability.core.usecase.ResendAlertDeliveryUseCase;
import com.lightningpom.observability.core.usecase.SilenceAlertRuleUseCase;
import com.lightningpom.observability.core.usecase.TestAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.UpdateAlertChannelUseCase;
import com.lightningpom.observability.core.usecase.UpdateAlertRuleUseCase;
import com.lightningpom.observability.infra.jdbc.alert.JdbcAlertDeliveryStore;
import com.lightningpom.observability.infra.jdbc.alert.JdbcAlertLeaseStore;
import com.lightningpom.observability.infra.jdbc.alert.JdbcAlertRuleStore;
import com.lightningpom.observability.infra.jdbc.alert.JdbcAlertStateStore;
import com.lightningpom.observability.infra.jdbc.observation.JdbcMetricHistoryStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.controlplane.security.InternalServiceTokenInterceptor;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.alert.JdbcAlertChannelStore;
import java.time.Clock;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
public class ObservabilityConfiguration {

    /** The fleet this service reads for its own views; the roster rows are shared, so is the use case. */
    /**
     * The peer-only builder: every outbound call here is to another service, never a public provider.
     * Attaching the internal token here means no client has to remember it.
     */
    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    @ConditionalOnMissingBean(RestClient.Builder.class)
    RestClient.Builder observabilityRestClientBuilder(@Value("${lightningpom.internal.token:}") String internalToken) {
        RestClient.Builder builder = RestClient.builder();
        if (internalToken != null && !internalToken.isBlank()) {
            builder.requestInterceptor(new InternalServiceTokenInterceptor(internalToken));
        }
        return builder;
    }

    @Bean
    ListAgentsUseCase listAgentsUseCase(AgentStore agents) {
        return new ListAgentsUseCase(agents);
    }

    /** Revoking a machine closes its session and stops its commands; both travel through the gateway's door. */
    @Bean
    CommandGateway commandGateway(
            RestClient.Builder builder,
            @Value("${lightningpom.remote.access-gateway.url:http://127.0.0.1:18081}") String baseUrl) {
        return new RemoteCommandGateway(builder, baseUrl);
    }

    @Bean
    RevokeAgentUseCase revokeAgentUseCase(
            AgentStore agents, CommandGateway gateway, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new RevokeAgentUseCase(agents, gateway, audit, unitOfWork);
    }

    @Bean
    AlertChannelStore alertChannelStore(JdbcTemplate jdbc) {
        return new JdbcAlertChannelStore(jdbc);
    }

    @Bean
    AlertRuleStore alertRuleStore(JdbcTemplate jdbc) {
        return new JdbcAlertRuleStore(jdbc);
    }

    @Bean
    AlertStateStore alertStateStore(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new JdbcAlertStateStore(jdbc, vendor);
    }

    @Bean
    AlertLeaseStore alertLeaseStore(JdbcTemplate jdbc) {
        return new JdbcAlertLeaseStore(jdbc);
    }

    @Bean
    AlertDeliveryStore alertDeliveryStore(JdbcTemplate jdbc) {
        return new JdbcAlertDeliveryStore(jdbc);
    }

    /**
     * Raw machine metric samples. The rollup table has no writer yet; a later slice adds the aggregation
     * to this port's implementation rather than a second store.
     */
    @Bean
    MetricHistoryStore metricHistoryStore(JdbcTemplate jdbc, DatabaseVendor vendor, TransactionTemplate transactions) {
        return new JdbcMetricHistoryStore(jdbc, vendor, transactions);
    }

    @Bean
    AlertChannelCipher alertChannelCipher(CredentialKeyring keyring) {
        return new AesGcmAlertChannelCipher(keyring);
    }

    @Bean
    AlertOutboundPolicy alertOutboundPolicy(
            @Value("${lightningpom.alerts.outbound.allow-http:false}") boolean allowHttp,
            @Value("${lightningpom.alerts.outbound.allow-private:false}") boolean allowPrivate,
            @Value("${lightningpom.alerts.outbound.allowed-hosts:}") String allowedHosts) {
        Set<String> hosts = Arrays.stream(allowedHosts.split(","))
                .map(String::trim)
                .filter(host -> !host.isEmpty())
                .collect(Collectors.toSet());
        return new AlertOutboundPolicy(allowHttp, allowPrivate, hosts);
    }

    @Bean
    HostResolver hostResolver() {
        return HostResolver.system();
    }

    @Bean
    WebhookHttpClient webhookHttpClient() {
        return new SocketWebhookHttpClient();
    }

    @Bean
    WebhookAlertSender webhookAlertSender(AlertOutboundPolicy policy, HostResolver resolver, WebhookHttpClient http) {
        return new WebhookAlertSender(policy, resolver, http);
    }

    /**
     * The SMTP sender asks the same outbound policy the webhook sender asks. It used to be wired without one,
     * which left a tenant-supplied host pointing the control plane at whatever it named - the guard existed in
     * this configuration and was simply not passed to this sender.
     */
    @Bean
    EmailAlertSender emailAlertSender(AlertOutboundPolicy policy, HostResolver resolver) {
        return new EmailAlertSender(policy, resolver);
    }

    @Bean
    AlertChannelSender alertChannelSender(WebhookAlertSender webhooks, EmailAlertSender emails) {
        return new DefaultAlertChannelSender(webhooks, emails);
    }

    @Bean
    CreateAlertChannelUseCase createAlertChannelUseCase(
            AlertChannelStore channels, AlertChannelCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateAlertChannelUseCase(channels, cipher, audit, unitOfWork);
    }

    @Bean
    UpdateAlertChannelUseCase updateAlertChannelUseCase(
            AlertChannelStore channels, AlertChannelCipher cipher, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new UpdateAlertChannelUseCase(channels, cipher, audit, unitOfWork);
    }

    @Bean
    ListAlertChannelsUseCase listAlertChannelsUseCase(AlertChannelStore channels) {
        return new ListAlertChannelsUseCase(channels);
    }

    @Bean
    ReadAlertSummaryUseCase readAlertSummaryUseCase(AlertRuleStore rules, AlertDeliveryStore deliveries) {
        return new ReadAlertSummaryUseCase(rules, deliveries);
    }

    @Bean
    DeleteAlertChannelUseCase deleteAlertChannelUseCase(
            AlertChannelStore channels, AlertRuleStore rules, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteAlertChannelUseCase(channels, rules, audit, unitOfWork);
    }

    @Bean
    AlertRuleOwners alertRuleOwners(UserStore users, AlertChannelStore channels) {
        return new AlertRuleOwners(users::membersAmong, channels);
    }

    @Bean
    CreateAlertRuleUseCase createAlertRuleUseCase(
            AlertRuleStore rules, AlertRuleOwners owners, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new CreateAlertRuleUseCase(rules, owners, audit, unitOfWork);
    }

    @Bean
    UpdateAlertRuleUseCase updateAlertRuleUseCase(
            AlertRuleStore rules, AlertRuleOwners owners, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new UpdateAlertRuleUseCase(rules, owners, audit, unitOfWork);
    }

    @Bean
    ListAlertRulesUseCase listAlertRulesUseCase(AlertRuleStore rules) {
        return new ListAlertRulesUseCase(rules);
    }

    @Bean
    DeleteAlertRuleUseCase deleteAlertRuleUseCase(AlertRuleStore rules, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new DeleteAlertRuleUseCase(rules, audit, unitOfWork);
    }

    @Bean
    SilenceAlertRuleUseCase silenceAlertRuleUseCase(AlertRuleStore rules, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new SilenceAlertRuleUseCase(rules, audit, unitOfWork);
    }

    @Bean
    TestAlertChannelUseCase testAlertChannelUseCase(
            AlertChannelStore channels,
            AlertChannelCipher cipher,
            AlertChannelSender sender,
            AlertDeliveryStore deliveries,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new TestAlertChannelUseCase(channels, cipher, sender, deliveries, audit, unitOfWork);
    }

    @Bean
    DeliverAlertsUseCase deliverAlertsUseCase(
            AlertDeliveryStore deliveries,
            AlertChannelStore channels,
            AlertChannelCipher cipher,
            AlertChannelSender sender,
            AlertStateStore states,
            AlertRuleStore rules) {
        return new DeliverAlertsUseCase(deliveries, channels, cipher, sender, states, rules);
    }

    @Bean
    ListAlertDeliveriesUseCase listAlertDeliveriesUseCase(AlertDeliveryStore deliveries) {
        return new ListAlertDeliveriesUseCase(deliveries);
    }

    @Bean
    ResendAlertDeliveryUseCase resendAlertDeliveryUseCase(
            AlertDeliveryStore deliveries, AuditRecorder audit, UnitOfWork unitOfWork) {
        return new ResendAlertDeliveryUseCase(deliveries, audit, unitOfWork);
    }

    @Bean
    AlertSnapshotBuilder alertSnapshotBuilder(
            AgentStore agents,
            TransferLedger transfers,
            BuildConfigStore configs,
            BuildRunStore runs,
            BuildReleaseStore releases,
            AgentSessionHandler sessions,
            ServiceRuntimeStore services) {
        return new AlertSnapshotBuilder(agents, transfers, configs, runs, releases, sessions::agentResources, services);
    }

    @Bean
    EvaluateAlertsUseCase evaluateAlertsUseCase(
            AlertRuleStore rules,
            AlertStateStore states,
            AlertLeaseStore leases,
            AlertSnapshotBuilder snapshots,
            AlertDeliveryStore deliveries,
            DeliverAlertsUseCase deliver,
            UnitOfWork unitOfWork) {
        return new EvaluateAlertsUseCase(rules, states, leases, snapshots, deliveries, deliver, unitOfWork);
    }

    @Bean
    PreviewAlertRuleUseCase previewAlertRuleUseCase(AlertRuleStore rules, AlertSnapshotBuilder snapshots) {
        return new PreviewAlertRuleUseCase(rules, snapshots);
    }

    @Bean
    ListAlertEventsUseCase listAlertEventsUseCase(AlertStateStore states) {
        return new ListAlertEventsUseCase(states);
    }

    @Bean
    AlertEvaluationScheduler alertEvaluationScheduler(
            EvaluateAlertsUseCase evaluator, ControlPlaneMetrics metrics, Clock clock) {
        return new AlertEvaluationScheduler(evaluator, metrics, clock);
    }

    /**
     * The daily cleanup of the metric history. Its windows are read through the platform's typed settings on
     * every pass, so changing them does not require a restart.
     */
    @Bean
    ReadMetricHistoryUseCase readMetricHistoryUseCase(AgentStore agents, MetricHistoryStore history) {
        return new ReadMetricHistoryUseCase(agents, history);
    }

    @Bean
    MetricHistoryCleanupScheduler metricHistoryCleanupScheduler(
            MetricHistoryStore history, SystemSettingsService settings, Clock clock, ControlPlaneMetrics metrics) {
        return new MetricHistoryCleanupScheduler(history, settings::retention, clock, metrics);
    }
}
