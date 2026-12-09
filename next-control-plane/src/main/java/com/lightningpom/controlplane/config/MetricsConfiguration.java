package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.MetricHistoryCleanupScheduler;
import com.lightningpom.controlplane.application.SystemSettingsService;
import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.MetricHistoryStore;
import com.lightningpom.core.usecase.ReadMetricHistoryUseCase;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * What the process publishes about itself: the meters the actuators expose, and the two live counts that only
 * the running handler can answer.
 *
 * <p>The live counts are gauges rather than counters because they are not events - a scrape reads how many
 * sessions exist at that moment, and a counter cannot go down when a machine disconnects. Binding them through
 * {@link MeterBinder} is Boot's own seam for exactly this: the binder is applied to the registry once the
 * context is up, and the handler it reads is the singleton that holds the maps.
 */
@Configuration(proxyBeanMethods = false)
public class MetricsConfiguration {

    /**
     * One recorder for the whole process. The audit gap gauge is deliberately built from the same
     * {@link AuditGapCounter} the dispatch use case ticks: a second instance would publish a number nobody ever
     * increments.
     */
    @Bean
    ControlPlaneMetrics controlPlaneMetrics(MeterRegistry registry, AuditGapCounter auditGaps) {
        return new ControlPlaneMetrics(registry, auditGaps);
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

    @Bean
    MeterBinder agentSessionGauges(AgentSessionHandler handler) {
        return registry -> {
            Gauge.builder(ControlPlaneMetrics.AGENT_SESSIONS_ACTIVE, handler, AgentSessionHandler::activeSessionCount)
                    .description("authenticated agent sessions this instance holds")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_CONNECTIONS_OPEN, handler, AgentSessionHandler::openConnectionCount)
                    .description("agent-endpoint transports open right now, handshaking included")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_CPU_PERCENT, handler, AgentSessionHandler::averageCpuPercent)
                    .description("average CPU percent across agents that sent a sample")
                    .register(registry);
            Gauge.builder(
                            ControlPlaneMetrics.AGENT_MEMORY_USED_RATIO,
                            handler,
                            AgentSessionHandler::averageMemoryUsedRatio)
                    .description("average used-memory ratio across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_DISK_USED_RATIO, handler, AgentSessionHandler::averageDiskUsedRatio)
                    .description("average used-disk ratio across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_LOAD1, handler, AgentSessionHandler::averageLoad1)
                    .description("average one-minute load across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_PROCESSES, handler, AgentSessionHandler::averageProcessCount)
                    .description("average process count across agents that sent a sample")
                    .register(registry);
            Gauge.builder(ControlPlaneMetrics.AGENT_METRICS_SAMPLES, handler, AgentSessionHandler::metricsSamples)
                    .description("agent sessions that have sent at least one host sample")
                    .register(registry);
        };
    }
}
