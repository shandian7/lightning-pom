package com.lightningpom.observability.controlplane.application;

import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.observability.core.usecase.EvaluateAlertsUseCase;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The alert domain's one scheduler. Every instance runs the scan; the per-tenant database lease decides which
 * one evaluates a tenant, and a dead instance's lease expires after two minutes.
 */
public final class AlertEvaluationScheduler {

    private final EvaluateAlertsUseCase evaluator;
    private final ControlPlaneMetrics metrics;
    private final String owner = UUID.randomUUID().toString();
    private final Clock clock;

    public AlertEvaluationScheduler(EvaluateAlertsUseCase evaluator, ControlPlaneMetrics metrics, Clock clock) {
        this.evaluator = evaluator;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${lightningpom.alerts.eval-scan-millis:30000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.alertEvaluationScheduler.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    /** One testable pass. */
    public int tick(Instant now) {
        // A tenant that fails its evaluation is reported here and left for the next pass; it must not end
        // the sweep for every tenant behind it. The tag matches the shared scheduler error handler's shape.
        int tenants = evaluator.evaluateDue(
                now,
                owner,
                failure -> metrics.schedulerFailed(failure.getClass().getSimpleName()));
        metrics.alertScan(tenants);
        return tenants;
    }
}
