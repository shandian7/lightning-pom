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
package com.lightningpom.audit.controlplane.application;

import com.lightningpom.core.audit.AuditAnchorKeeper;
import com.lightningpom.core.audit.AuditAnchorSink;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.observation.AuditAnchorVerdictStore;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Publishes one anchor per tenant, on a timer, so a rewrite has something to disagree with.
 *
 * <p>The chain check that ships with the product walks the trail and compares each row with its predecessor. That
 * catches an edit made in place and misses a tail that was rewritten and re-hashed by whoever owns the database.
 * The anchor is the fact the database cannot restate, so this job's whole value is that it runs on a clock rather
 * than on a request: a trail nobody looked at is exactly the trail a rewrite survives.
 *
 * <p>Each pass compares before it witnesses. Publishing first would record a rewritten chain as the newest
 * truth and leave two witnesses contradicting each other - and the second one is what an auditor would read. A
 * chain that disagrees with its last anchor is reported and skipped, so the earlier witness stays the last word
 * on what that history used to be.
 *
 * <p>A disabled sink is not an error and not a silent success. It is logged once per start, at warning, because a
 * deployment that believes it is anchoring while nothing is written has the worst of both postures.
 *
 * <p>Every instance runs the scan. That is safe rather than merely tolerable: anchors are idempotent at an
 * unchanged head, and a second instance publishing the same sequence with the same hash is skipped by the sink.
 * A head that moved between two instances' reads produces two different sequences, which is also fine - the log is
 * a sequence of witnesses, not a state machine.
 *
 * <p>The initial delay matters for the reason {@code StartupPhases} records: {@code @Scheduled} work begins at
 * refresh completion, before the seed runners have finished. Two minutes is long past that, and a first pass over
 * an empty tenant list would anchor nothing anyway.
 */
public final class AuditAnchorScheduler {

    private static final System.Logger LOG = System.getLogger(AuditAnchorScheduler.class.getName());

    /**
     * Rows per read while comparing the chain with its last anchor. The comparison walks from the first row to
     * the anchored sequence once per tenant per pass, which is the same arithmetic the operator-facing health
     * check does on demand - tens of milliseconds for tens of thousands of entries. A deployment whose trail is
     * far larger than that should lengthen the interval rather than shorten this page.
     */
    private static final int PAGE_SIZE = 500;

    private final TenantStore tenants;
    private final AuditAnchorKeeper keeper;
    private final AuditAnchorSink sink;
    private final Clock clock;
    private final AuditAnchorVerdictStore verdicts;
    private final ControlPlaneMetrics metrics;
    private final AtomicBoolean reportedDisabled = new AtomicBoolean();

    /**
     * The shape a caller that keeps no record of its own uses: the scheduler with a store of its own and
     * meters that go to a registry of its own. The wired shape passes the shared objects instead, so a
     * deployment reads one set of numbers rather than one per scheduler.
     */
    public AuditAnchorScheduler(TenantStore tenants, AuditAnchorKeeper keeper, AuditAnchorSink sink, Clock clock) {
        this(
                tenants,
                keeper,
                sink,
                clock,
                new AuditAnchorVerdictStore(),
                new ControlPlaneMetrics(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()));
    }

    public AuditAnchorScheduler(
            TenantStore tenants,
            AuditAnchorKeeper keeper,
            AuditAnchorSink sink,
            Clock clock,
            AuditAnchorVerdictStore verdicts,
            ControlPlaneMetrics metrics) {
        this.tenants = tenants;
        this.keeper = keeper;
        this.sink = sink;
        this.clock = clock;
        this.verdicts = verdicts;
        this.metrics = metrics;
    }

    @Scheduled(
            fixedDelayString = "${lightningpom.audit.anchor-scan-millis:900000}",
            initialDelayString = "${lightningpom.audit.anchor-initial-delay-millis:120000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.auditAnchorScheduler.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    /**
     * One testable pass. A tenant whose publish failed is logged and skipped; the scan continues, because one
     * tenant's unwritable anchor line must not stop the others from being witnessed.
     *
     * @return how many tenants were anchored in this pass, which is what a test asserts on and what an operator
     *     watching the log line reads
     */
    public int tick(Instant now) {
        if (!sink.enabled()) {
            if (reportedDisabled.compareAndSet(false, true)) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "audit anchoring is disabled: no anchor directory is configured, so no chain has an"
                                + " outside witness");
            }
            return 0;
        }
        int anchored = 0;
        int failed = 0;
        for (TenantRecord tenant : tenants.listAll()) {
            try {
                // Compare before witnessing. Anchoring first would put the rewritten chain on record as the
                // truth and leave the earlier witness contradicting a later one - the one sequence the log
                // cannot recover from. A contradiction stops this tenant's pass instead.
                AuditAnchorKeeper.AnchorVerdict verdict = keeper.verify(tenant.id(), PAGE_SIZE);
                // The comparison is recorded whether it agreed or not: the health endpoint answers with the
                // newest one, and a comparison nobody kept is a comparison nobody can be told about.
                AuditAnchorVerdictStore.Verdict recorded = AuditAnchorVerdictStore.Verdict.of(verdict, now);
                verdicts.recordVerdict(tenant.id(), recorded);
                metrics.anchorCompared(recorded.kind().tag());
                metrics.anchorAge(
                        Math.max(0, now.toEpochMilli() - recorded.observedAt().toEpochMilli()));
                if (verdict.anchored() && !verdict.intact()) {
                    failed++;
                    LOG.log(
                            System.Logger.Level.ERROR,
                            "audit chain for tenant " + tenant.id() + " disagrees with its last anchor: "
                                    + verdict.problem() + ". No new anchor was written; preserve the database and"
                                    + " the anchor file before anything else runs.");
                    continue;
                }
                if (keeper.publish(tenant.id(), now).isPresent()) {
                    anchored++;
                }
            } catch (IllegalStateException | UncheckedIOException failure) {
                failed++;
                metrics.schedulerFailed(failure.getClass().getSimpleName());
                LOG.log(
                        System.Logger.Level.ERROR,
                        "audit anchor for tenant " + tenant.id() + " was not published: " + failure.getMessage(),
                        failure);
            }
        }
        if (failed > 0) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "audit anchoring pass finished with " + anchored + " anchored and " + failed
                            + " refused; a refusal is a finding, not a retry");
        }
        return anchored;
    }
}
