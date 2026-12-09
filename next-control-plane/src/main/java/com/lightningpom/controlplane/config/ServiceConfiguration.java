package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.ServiceSessionMirror;
import com.lightningpom.controlplane.service.AesGcmServiceEnvironmentCipher;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.WebSocketServiceGateway;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.service.ServiceDefinitionStore;
import com.lightningpom.core.service.ServiceEnvironmentCipher;
import com.lightningpom.core.service.ServiceRuntimeStore;
import com.lightningpom.core.script.ScriptStore;
import com.lightningpom.core.usecase.ClearServiceLogsUseCase;
import com.lightningpom.core.usecase.CreateServiceUseCase;
import com.lightningpom.core.usecase.DeleteServiceUseCase;
import com.lightningpom.core.usecase.GetServiceRuntimeUseCase;
import com.lightningpom.core.usecase.GetServiceUseCase;
import com.lightningpom.core.usecase.ListServicesUseCase;
import com.lightningpom.core.usecase.ReadServiceLogsUseCase;
import com.lightningpom.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.core.usecase.ReconcileServicesUseCase;
import com.lightningpom.core.usecase.RecordServiceRuntimeUseCase;
import com.lightningpom.core.usecase.RestartServiceUseCase;
import com.lightningpom.core.usecase.StartServiceUseCase;
import com.lightningpom.core.usecase.StopServiceUseCase;
import com.lightningpom.core.usecase.UpdateServiceUseCase;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The constant-service domain (roadmap M14): the envelope its environment travels in, the socket gateway that
 * delivers definitions, the ten use cases, and the reconcile/mirror hooks the session handler calls.
 *
 * <p>The mirror bean is also the wiring point for the handler: it is created at startup whether or not a
 * controller names it, and installing it there keeps the dependency one-way - the handler never imports the
 * service use cases.
 */
@Configuration(proxyBeanMethods = false)
public class ServiceConfiguration {

    @Bean
    ServiceEnvironmentCipher serviceEnvironmentCipher(CredentialKeyring keyring) {
        return new AesGcmServiceEnvironmentCipher(keyring);
    }

    @Bean
    ServiceGateway serviceGateway(AgentSessionHandler sessions) {
        return new WebSocketServiceGateway(sessions);
    }

    @Bean
    CreateServiceUseCase createServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        return new CreateServiceUseCase(definitions, cipher, agents, gateway, audit, unitOfWork, scripts);
    }

    @Bean
    ListServicesUseCase listServicesUseCase(ServiceDefinitionStore definitions) {
        return new ListServicesUseCase(definitions);
    }

    @Bean
    GetServiceUseCase getServiceUseCase(ServiceDefinitionStore definitions) {
        return new GetServiceUseCase(definitions);
    }

    @Bean
    GetServiceRuntimeUseCase getServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        return new GetServiceRuntimeUseCase(runtimes);
    }

    /**
     * The runtime mirror as the caller may read it: the tenant comes from the caller, never from the row the
     * mirror happens to sit next to.
     */
    @Bean
    ReadServiceRuntimeUseCase readServiceRuntimeUseCase(ServiceRuntimeStore runtimes) {
        return new ReadServiceRuntimeUseCase(runtimes);
    }

    @Bean
    UpdateServiceUseCase updateServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            ScriptStore scripts) {
        return new UpdateServiceUseCase(definitions, cipher, agents, gateway, audit, unitOfWork, scripts);
    }

    @Bean
    DeleteServiceUseCase deleteServiceUseCase(
            ServiceDefinitionStore definitions,
            ServiceRuntimeStore runtimes,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        return new DeleteServiceUseCase(definitions, runtimes, agents, gateway, audit, unitOfWork);
    }

    @Bean
    StartServiceUseCase startServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    StopServiceUseCase stopServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new StopServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    RestartServiceUseCase restartServiceUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new RestartServiceUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ReadServiceLogsUseCase readServiceLogsUseCase(
            ServiceDefinitionStore definitions, AgentStore agents, ServiceGateway gateway) {
        return new ReadServiceLogsUseCase(definitions, agents, gateway);
    }

    @Bean
    ClearServiceLogsUseCase clearServiceLogsUseCase(
            ServiceDefinitionStore definitions,
            AgentStore agents,
            ServiceGateway gateway,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter auditGaps) {
        return new ClearServiceLogsUseCase(definitions, agents, gateway, audit, unitOfWork, auditGaps);
    }

    @Bean
    ReconcileServicesUseCase reconcileServicesUseCase(
            ServiceDefinitionStore definitions,
            ServiceEnvironmentCipher cipher,
            AgentStore agents,
            ServiceGateway gateway) {
        return new ReconcileServicesUseCase(definitions, cipher, agents, gateway);
    }

    @Bean
    RecordServiceRuntimeUseCase recordServiceRuntimeUseCase(
            ServiceDefinitionStore definitions, ServiceRuntimeStore runtimes) {
        return new RecordServiceRuntimeUseCase(definitions, runtimes);
    }

    @Bean(destroyMethod = "close")
    ServiceSessionMirror serviceSessionMirror(
            ReconcileServicesUseCase reconcile, RecordServiceRuntimeUseCase runtime, AgentSessionHandler sessions) {
        ServiceSessionMirror mirror = new ServiceSessionMirror(reconcile, runtime);
        sessions.serviceListener(mirror);
        return mirror;
    }
}
