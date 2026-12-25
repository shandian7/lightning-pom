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
package com.lightningpom.platform.controlplane.config;

/**
 * The startup timeline, written down instead of remembered.
 *
 * <p>What actually happens, in the order the platform guarantees it:
 *
 * <ol>
 *   <li><strong>Migration</strong> — {@code FlywayMigrator} runs Flyway in its constructor, during singleton
 *       instantiation; by the time the context refresh completes the schema is current, and every later step
 *       assumes it.</li>
 *   <li><strong>Pre-web bootstrap</strong> — {@code BootstrapAdminRunner} is a {@code
 *       SmartInitializingSingleton} on purpose: singletons are done before the web server starts, so the
 *       bootstrap admin exists by the time a port can answer. An {@code ApplicationRunner} would leave a
 *       window where the port serves logins nobody can pass.</li>
 *   <li><strong>Seed runners</strong> — the {@code ApplicationRunner}s below run in {@code @Order} after the
 *       web server is up but before {@code ApplicationReadyEvent}: RBAC role templates first, the platform
 *       admin grant second. They are independent today, and the order says which one to debug when a first
 *       boot is half-seeded.</li>
 *   <li><strong>Operational runners</strong> — upgrade outcome reporting and deployment warnings run last,
 *       reading a platform the seeds have finished making.</li>
 *   <li><strong>Pipeline runners</strong> — the pipeline reconciler and executor come after those, because they
 *       act with the roles the seeds have just written: the reconciler converges the runs a previous instance
 *       left behind, and the executor advances the ones that are still live.</li>
 * </ol>
 *
 * <p>The schedulers are the honest caveat: {@code @Scheduled} tasks begin at refresh completion, which is
 * <em>before</em> the seed runners run. On a first boot that is harmless (the tables are migrated but empty),
 * and a scheduler whose first scan genuinely needs seeded state must add an explicit {@code initialDelay} or
 * make the scan itself wait for readiness - the {@code MetricHistoryCleanupScheduler} already does the
 * latter's job with a sixty-second delay. This paragraph is the contract: nobody gets to discover the race
 * by accident twice.
 *
 * <p>The {@code StartupPhaseInventoryTest} reads the {@code @Order} values below instead of trusting bean
 * definition order; a new runner without a phase fails that gate.
 */
public final class StartupPhases {

    /** Tenant role templates: the foundation every permission decision later reads. */
    public static final int SEED_RBAC = 100;

    /** The platform administrator grant from deployment configuration. */
    public static final int SEED_PLATFORM_ADMIN = 200;

    /** Reporting the outcome of the last platform upgrade, once the platform is up to answer for it. */
    public static final int OPERATIONAL = 300;

    /** Deployment warnings that only read the environment. */
    public static final int WARNINGS = 400;

    /**
     * The pipeline reconciler and executor: they reconcile the runs a previous instance left behind and pick
     * up the work a manual trigger started, so they run after the seeds have written the roles they act with.
     */
    public static final int PIPELINE = 500;

    private StartupPhases() {}
}
