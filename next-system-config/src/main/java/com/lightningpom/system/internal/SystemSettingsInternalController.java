package com.lightningpom.system.internal;

import com.lightningpom.core.observation.MetricRetention;
import com.lightningpom.system.controlplane.application.SystemSettingsService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The metric retention windows, for the service that cleans up on them.
 *
 * <p>The settings belong to this process; a cleanup pass elsewhere asks rather than reading the table, so the
 * window it acts on is always the one an operator set here. Durations cross as milliseconds because a JSON reader
 * has no platform duration type.
 */
@RestController
@RequestMapping("/internal/system-settings")
public class SystemSettingsInternalController {

    private final SystemSettingsService settings;

    public SystemSettingsInternalController(SystemSettingsService settings) {
        this.settings = settings;
    }

    @PostMapping("/retention")
    public RetentionView retention() {
        MetricRetention retention = settings.retention();
        return new RetentionView(retention.raw().toMillis(), retention.rollup().toMillis());
    }

    public record RetentionView(long rawMillis, long rollupMillis) {}
}
