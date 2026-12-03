package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.alert.AesGcmAlertChannelCipher;
import com.lightningpom.controlplane.alert.AlertOutboundPolicy;
import com.lightningpom.controlplane.alert.DefaultAlertChannelSender;
import com.lightningpom.controlplane.alert.EmailAlertSender;
import com.lightningpom.controlplane.alert.HostResolver;
import com.lightningpom.controlplane.alert.SocketWebhookHttpClient;
import com.lightningpom.controlplane.alert.WebhookAlertSender;
import com.lightningpom.controlplane.alert.WebhookHttpClient;
import com.lightningpom.controlplane.application.AlertEvaluationScheduler;
import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.alert.AlertChannelCipher;
import com.lightningpom.core.alert.AlertChannelSender;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.alert.AlertDeliveryStore;
import com.lightningpom.core.alert.AlertLeaseStore;
import com.lightningpom.core.alert.AlertRuleOwners;
import com.lightningpom.core.alert.AlertRuleStore;
import com.lightningpom.core.alert.AlertSnapshotBuilder;
import com.lightningpom.core.alert.AlertStateStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildReleaseStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.core.usecase.CreateAlertChannelUseCase;
import com.lightningpom.core.usecase.CreateAlertRuleUseCase;
import com.lightningpom.core.usecase.DeleteAlertChannelUseCase;
import com.lightningpom.core.usecase.DeleteAlertRuleUseCase;
import com.lightningpom.core.usecase.DeliverAlertsUseCase;
import com.lightningpom.core.usecase.EvaluateAlertsUseCase;
import com.lightningpom.core.usecase.ListAlertChannelsUseCase;
import com.lightningpom.core.usecase.ListAlertDeliveriesUseCase;
import com.lightningpom.core.usecase.ListAlertEventsUseCase;
import com.lightningpom.core.usecase.ListAlertRulesUseCase;
import com.lightningpom.core.usecase.PreviewAlertRuleUseCase;
import com.lightningpom.core.usecase.ReadAlertSummaryUseCase;
import com.lightningpom.core.usecase.ResendAlertDeliveryUseCase;
import com.lightningpom.core.usecase.SilenceAlertRuleUseCase;
import com.lightningpom.core.usecase.TestAlertChannelUseCase;
import com.lightningpom.core.usecase.UpdateAlertChannelUseCase;
import com.lightningpom.core.usecase.UpdateAlertRuleUseCase;
import java.time.Clock;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Alert channel wiring. The outbound policy is deployment configuration, not a tenant field: a deployment that
 * runs its own receiver on a private network says so once here, and every tenant's webhook is checked against it.
 */
@Configuration(proxyBeanMethods = false)
public class AlertConfiguration {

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
}
