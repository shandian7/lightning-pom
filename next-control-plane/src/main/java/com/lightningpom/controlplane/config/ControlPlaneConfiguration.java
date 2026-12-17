package com.lightningpom.controlplane.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Wires the use cases to their adapters by hand rather than by annotation on the classes, so the core stays
 * free of a container and the assembly graph is readable in one place.
 *
 * <p>The wiring itself lives with its domain - {@link PersistenceConfiguration} for the stores,
 * {@link IdentityConfiguration} for who the operators are, {@link AgentSessionConfiguration} for the machines
 * and their socket, {@link TransferConfiguration} for the bytes in motion, and {@link AuditConfiguration} for
 * reading the record back - and this root imports every configuration class in this package so there is exactly
 * one entry a reader (or a delivery assertion) walks in through.
 *
 * <p>The list is complete on purpose. Spring also finds these classes through component scan (they are
 * {@code @Configuration} classes and this package sits below the application class), so the import is not what
 * makes them beans; it is what makes the entry point answer "what is in this application" without a scan. The
 * two exceptions are by shape, not by choice: this class cannot import itself, and
 * {@link ErrorContractHandlers} is a {@code @Component} rather than a configuration class.
 *
 * <p>Bean names are the wiring contract and did not move with their methods: a bean is found by the name it has
 * always had, not by the file it happens to live in this week.
 */
@Configuration(proxyBeanMethods = false)
@Import({
    PersistenceConfiguration.class,
    IdentityConfiguration.class,
    IdentityGuardConfiguration.class,
    AgentSessionConfiguration.class,
    ClusterAgentSessionConfiguration.class,
    AgentUpgradeConfiguration.class,
    AgentUpgradeObserverConfiguration.class,
    TransferConfiguration.class,
    UpdateConfiguration.class,
    AuditConfiguration.class,
    DeploymentWarningsConfiguration.class,
    AssetConfiguration.class,
    AlertConfiguration.class,
    BuildConfiguration.class,
    DockerConfiguration.class,
    MfaConfiguration.class,
    MetricsConfiguration.class,
    OidcConfiguration.class,
    PipelineConfiguration.class,
    PipelineManagementConfiguration.class,
    SchedulerObservationConfiguration.class,
    ScriptConfiguration.class,
    ServiceConfiguration.class,
    SecurityConfiguration.class,
    SpaShellConfiguration.class,
    SystemConfiguration.class,
    TerminalConfiguration.class,
    TerminalWebSocketConfiguration.class,
    TimeConfiguration.class,
    VariableConfiguration.class,
    WebSocketRegistrationConfiguration.class
})
public class ControlPlaneConfiguration {}
