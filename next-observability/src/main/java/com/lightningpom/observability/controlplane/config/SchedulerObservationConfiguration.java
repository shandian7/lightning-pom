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
package com.lightningpom.observability.controlplane.config;

import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Gives the scheduled sweeps one observable thread and one failure counter.
 *
 * <p>Spring's default scheduler handler logs an escaping exception and moves on. That is correct for keeping
 * the next pass alive, but it leaves a repeatedly failing sweep visible only to whoever reads the log. The
 * counter is shared by every {@code @Scheduled} method because they share this scheduler; the tag is the
 * exception type, which separates a transient datasource failure from a coding bug without inventing a metric
 * per class.
 *
 * <p>The pool stays at one thread on purpose: several sweeps share the same database leases, and running them
 * concurrently would change the contention they were written to tolerate rather than make them faster.
 */
@Configuration(proxyBeanMethods = false)
public class SchedulerObservationConfiguration implements SchedulingConfigurer {

    private static final System.Logger LOG = System.getLogger(SchedulerObservationConfiguration.class.getName());

    private final ControlPlaneMetrics metrics;

    public SchedulerObservationConfiguration(ControlPlaneMetrics metrics) {
        this.metrics = metrics;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("lightningpom-scheduler-");
        scheduler.setErrorHandler(failure -> {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.log(
                    System.Logger.Level.ERROR,
                    "a scheduled pass failed: " + failure.getClass().getName(),
                    failure);
        });
        scheduler.initialize();
        registrar.setTaskScheduler(scheduler);
    }
}
