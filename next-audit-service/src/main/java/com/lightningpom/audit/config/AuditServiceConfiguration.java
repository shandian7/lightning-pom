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
package com.lightningpom.audit.config;

import com.lightningpom.audit.controlplane.application.AuditAnchorScheduler;
import com.lightningpom.audit.controlplane.application.IpGeoAutoUpdateScheduler;
import com.lightningpom.audit.controlplane.audit.DisabledAuditAnchorSink;
import com.lightningpom.audit.controlplane.audit.FileAuditAnchorLog;
import com.lightningpom.audit.core.geo.IpGeoService;
import com.lightningpom.audit.core.usecase.ReadTenantTrailUseCase;
import com.lightningpom.audit.core.usecase.VerifyAuditChainUseCase;
import com.lightningpom.audit.infra.http.IpGeoRemoteFetcher;
import com.lightningpom.audit.infra.jdbc.audit.AuditOutboxRelay;
import com.lightningpom.audit.infra.jdbc.audit.JdbcAuditReadModelStore;
import com.lightningpom.audit.infra.jdbc.geo.JdbcIpGeoStore;
import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.audit.AuditAnchorSink;
import com.lightningpom.core.audit.AuditChainQuery;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditAnchorVerdictStore;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class AuditServiceConfiguration {

    /**
     * The audit service answers from its own read model, not from the writers' chain table. The relay is
     * the only writer of that table; {@code @Primary} makes every read-side use case take this bean while
     * the platform's {@code JdbcAuditRecorder} stays available for audit-service's own local writes.
     */
    @Bean
    @Primary
    AuditChainQuery auditReadModel(JdbcTemplate jdbc, AuditOutboxRelay relay) {
        return new JdbcAuditReadModelStore(jdbc, relay);
    }

    @Bean
    AuditOutboxRelay auditOutboxRelay(JdbcTemplate jdbc, DatabaseVendor vendor) {
        return new AuditOutboxRelay(jdbc, vendor);
    }

    /**
     * 500 per read and a 50 000 event cap: hashing that many is tens of milliseconds, and a trail
     * longer than the cap is a job rather than a request -- the endpoint reports
     * {@code complete=false} instead of pretending it finished.
     */
    @Bean
    VerifyAuditChainUseCase verifyAuditChainUseCase(AuditChainQuery audit) {
        return new VerifyAuditChainUseCase(audit, 500, 50_000);
    }

    /**
     * The time-ordered tenant trajectory across every service. Kept next to the verifier because the two
     * answer different questions and must not be confused: this one lays the chains out, that one checks
     * each chain's links.
     */
    @Bean
    ReadTenantTrailUseCase readTenantTrailUseCase(AuditChainQuery audit) {
        return new ReadTenantTrailUseCase(audit);
    }

    /**
     * Anchors are off unless a directory is named. That is the conservative default on purpose - the product
     * does not start writing state beside the database because it can - and the scheduler says so at warning
     * level once per start rather than letting a deployment believe it is anchoring.
     */
    @Bean
    AuditAnchorSink auditAnchorSink(@Value("${lightningpom.audit.anchor-directory:}") String directory) {
        if (directory == null || directory.isBlank()) {
            return new DisabledAuditAnchorSink();
        }
        return new FileAuditAnchorLog(Path.of(directory));
    }

    @Bean
    JdbcIpGeoStore ipGeoStore(JdbcTemplate jdbc) {
        return new JdbcIpGeoStore(jdbc);
    }

    @Bean
    IpGeoRemoteFetcher ipGeoRemoteFetcher() {
        return new IpGeoRemoteFetcher();
    }

    @Bean
    IpGeoService ipGeoService(
            JdbcIpGeoStore store,
            AuditRecorder audit,
            PlatformAdminStore platformAdmins,
            @Value("${lightningpom.ip-geo.auto-update.url:}") String remoteUrl,
            @Value("${lightningpom.ip-geo.auto-update.enabled:false}") boolean remoteEnabled) {
        return new IpGeoService(store, audit, platformAdmins, remoteUrl, remoteEnabled);
    }

    @Bean
    IpGeoAutoUpdateScheduler ipGeoAutoUpdateScheduler(
            IpGeoService geo,
            IpGeoRemoteFetcher fetcher,
            Clock clock,
            @Value("${lightningpom.ip-geo.auto-update.interval-minutes:1440}") long intervalMinutes) {
        return new IpGeoAutoUpdateScheduler(geo, fetcher, clock, Duration.ofMinutes(Math.max(1, intervalMinutes)));
    }

    @Bean
    AuditAnchorScheduler auditAnchorScheduler(
            TenantStore tenants,
            AuditAnchorKeeper keeper,
            AuditAnchorSink anchors,
            Clock clock,
            AuditAnchorVerdictStore verdicts,
            ControlPlaneMetrics metrics) {
        metrics.anchorDisabled(!anchors.enabled());
        return new AuditAnchorScheduler(tenants, keeper, anchors, clock, verdicts, metrics);
    }
}
