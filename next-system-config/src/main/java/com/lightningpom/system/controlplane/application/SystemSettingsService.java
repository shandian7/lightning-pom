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
package com.lightningpom.system.controlplane.application;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.observation.MetricRetention;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.system.InstalledVersion;
import com.lightningpom.core.system.SystemSettingsStore;
import com.lightningpom.system.core.system.PlatformDatabase;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The installation's small, typed setting surface and its read-only identity. A setting is not a bag of
 * arbitrary keys: every name below has a validator, and a value that fails it is refused before it reaches the
 * table. The console is the only writer, and only a platform administrator reaches it.
 */
public final class SystemSettingsService {

    public static final String UPDATE_ACTION = "system.config.update";

    /** The jar this delivery is packaged as (the repackage appends {@code -exec}). */
    private static final Pattern VERSIONED_JAR = Pattern.compile("next-control-plane-(.+?)(?:-exec)?\\.jar");

    private static final String VERSION_FALLBACK = "dev";

    private static final Map<String, String> DEFAULTS = Map.of(
            "site.name", "LightningPom",
            "site.base-url", "",
            "metrics.raw-retention-hours", "24",
            "metrics.rollup-retention-days", "7");

    private final SystemSettingsStore settings;
    private final PlatformDatabase database;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SystemSettingsService(
            SystemSettingsStore settings, PlatformDatabase database, AuditRecorder audit, UnitOfWork unitOfWork) {
        this.settings = settings;
        this.database = database;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public Map<String, String> config() {
        requirePlatformAdmin();
        Map<String, String> out = new LinkedHashMap<>(DEFAULTS);
        out.putAll(settings.readAll());
        return out;
    }

    /**
     * The two retention windows the cleanup scheduler reads. No platform-admin check: this is an internal
     * read by a scheduled job, not a settings page, and a malformed stored value falls back to the documented
     * default rather than deleting an unexpected window.
     */
    public MetricRetention retention() {
        int raw = storedInteger("metrics.raw-retention-hours", 24, 1, 168);
        int rollup = storedInteger("metrics.rollup-retention-days", 7, 2, 30);
        return new MetricRetention(Duration.ofHours(raw), Duration.ofDays(rollup));
    }

    private int storedInteger(String key, int fallback, int min, int max) {
        String value = settings.read(key).orElse(null);
        if (value == null) {
            return fallback;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed >= min && parsed <= max ? parsed : fallback;
        } catch (NumberFormatException _) {
            return fallback;
        }
    }

    private static String integer(String value, int min, int max, String message) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed < min || parsed > max) {
                throw new IllegalArgumentException(message);
            }
            return Integer.toString(parsed);
        } catch (NumberFormatException _) {
            throw new IllegalArgumentException(message);
        }
    }

    public Info info() {
        requirePlatformAdmin();
        String database = this.database.vendorName();
        // The same resolver the upgrade precheck uses: a packaged control plane reads its jar, a source
        // run reads the release directory. Either way the page stops reporting "dev" when it is not.
        String version = InstalledVersion.current(SystemSettingsService.class, VERSIONED_JAR, VERSION_FALLBACK);
        String instance = System.getenv("HOSTNAME");
        if (instance == null || instance.isBlank()) {
            instance = System.getenv("COMPUTERNAME");
        }
        return new Info(
                version == null || version.isBlank() ? "dev" : version,
                database == null ? "unknown" : database,
                instance == null || instance.isBlank() ? "unknown" : instance);
    }

    public Map<String, String> update(String actor, Map<String, String> values, Instant now) {
        requirePlatformAdmin();
        if (values == null || values.isEmpty()) {
            throw new IllegalArgumentException("at least one setting is required");
        }
        Map<String, String> checked = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            checked.put(entry.getKey(), validateSetting(entry.getKey(), entry.getValue()));
        }
        unitOfWork.run(() -> persistSettings(checked, actor, now));
        return config();
    }

    private static String validateSetting(String key, String raw) {
        String value = raw == null ? "" : raw.trim();
        return switch (key) {
            case "site.name" -> siteName(value);
            case "site.base-url" -> siteBaseUrl(value);
            case "metrics.raw-retention-hours" ->
                integer(value, 1, 168, "metrics.raw-retention-hours must be 1 to 168");
            case "metrics.rollup-retention-days" ->
                integer(value, 2, 30, "metrics.rollup-retention-days must be 2 to 30");
            default -> throw new IllegalArgumentException("unknown setting " + key);
        };
    }

    private static String siteName(String value) {
        if (value.isEmpty() || value.length() > 64 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("site.name must be 1 to 64 printable characters");
        }
        return value;
    }

    private static String siteBaseUrl(String value) {
        if (!value.isEmpty()) {
            URI uri = URI.create(value);
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                throw new IllegalArgumentException("site.base-url must be an http(s) URL");
            }
        }
        return value;
    }

    private void persistSettings(Map<String, String> checked, String actor, Instant now) {
        for (Map.Entry<String, String> entry : checked.entrySet()) {
            settings.write(entry.getKey(), entry.getValue(), actor, now);
        }
        audit.append(AuditEvent.of(
                TenantId.STANDALONE,
                actor,
                UPDATE_ACTION,
                AuditTargets.SYSTEM_CONFIG,
                AuditDetails.of("count", Integer.toString(checked.size())),
                now));
    }

    private void requirePlatformAdmin() {
        var snapshot = PermissionContext.current();
        if (snapshot == null || !snapshot.platformAdmin()) {
            throw new AuthorizationException("only a platform administrator may read or write platform settings");
        }
    }

    public record Info(String version, String database, String instance) {}
}
