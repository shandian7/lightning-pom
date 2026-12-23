package com.lightningpom.system.controlplane.controller;

import com.lightningpom.core.security.Principal;
import com.lightningpom.system.controlplane.application.SystemSettingsService;
import java.time.Clock;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only installation identity and the typed platform settings. Platform-admin only. */
@RestController
@RequestMapping(path = "/api/v1/system")
public class SystemController {

    private final SystemSettingsService settings;

    private final Clock clock;

    public SystemController(SystemSettingsService settings, Clock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    @GetMapping(path = "/info")
    public SystemSettingsService.Info info() {
        return settings.info();
    }

    @GetMapping(path = "/config")
    public Map<String, String> config() {
        return settings.config();
    }

    @PutMapping(path = "/config")
    public Map<String, String> update(@AuthenticationPrincipal Principal caller, @RequestBody UpdateConfigBody body) {
        return settings.update(caller.id(), body.values(), clock.instant());
    }

    public record UpdateConfigBody(Map<String, String> values) {}
}
