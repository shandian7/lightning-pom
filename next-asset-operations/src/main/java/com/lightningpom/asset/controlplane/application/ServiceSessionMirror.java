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
package com.lightningpom.asset.controlplane.application;

import com.lightningpom.asset.core.usecase.ReconcileServicesUseCase;
import com.lightningpom.asset.core.usecase.RecordServiceRuntimeUseCase;
import com.lightningpom.controlplane.session.ServiceSessionListener;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The session handler's service-domain hooks: catch an agent's definitions up when it authenticates, and
 * mirror the runtime reports it sends unsolicited.
 *
 * <p>Both run off the socket reader. A reconcile delivers one definition at a time and waits for each ack, and a
 * report writes a row; neither belongs in the thread that has to keep decoding frames, and the latest state is
 * what the next report or the next connect re-establishes. A failure is logged rather than rethrown for the same
 * reason - it is one report, not the connection, and the agent keeps reporting.
 */
public final class ServiceSessionMirror implements ServiceSessionListener, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ServiceSessionMirror.class);

    /** Reconciles and report writes arrive once per agent connect or report; sixty-four at once is far past a fleet. */
    private static final int MAX_CONCURRENT_HOOKS = 64;

    private final BiConsumer<TenantId, AgentId> reconcile;
    private final BiConsumer<TenantId, ServiceRuntimeReport> mirror;
    private final Executor executor;

    public ServiceSessionMirror(ReconcileServicesUseCase reconcile, RecordServiceRuntimeUseCase runtime) {
        this(reconcile::reconcile, runtime::record);
    }

    ServiceSessionMirror(BiConsumer<TenantId, AgentId> reconcile, BiConsumer<TenantId, ServiceRuntimeReport> mirror) {
        this(
                reconcile,
                mirror,
                new BoundedContextExecutor(
                        Executors.newThreadPerTaskExecutor(
                                Thread.ofVirtual().name("service-session-", 0).factory()),
                        MAX_CONCURRENT_HOOKS));
    }

    ServiceSessionMirror(
            BiConsumer<TenantId, AgentId> reconcile,
            BiConsumer<TenantId, ServiceRuntimeReport> mirror,
            Executor executor) {
        this.reconcile = reconcile;
        this.mirror = mirror;
        this.executor = executor;
    }

    @Override
    public void authenticated(TenantId tenant, AgentId agentId) {
        executor.execute(PermissionContext.legacyTask("background.serviceSessionMirror.reconcile", () -> {
            try {
                reconcile.accept(tenant, agentId);
            } catch (RuntimeException failure) {
                log.warn("service reconcile failed for agent {}: {}", agentId, bounded(failure));
            }
        }));
    }

    @Override
    public void runtimeReport(TenantId tenant, ServiceRuntimeReport report) {
        executor.execute(PermissionContext.legacyTask("background.serviceSessionMirror.runtimeReport", () -> {
            try {
                mirror.accept(tenant, report);
            } catch (RuntimeException failure) {
                log.warn("service runtime report dropped for agent {}: {}", report.agentId(), bounded(failure));
            }
        }));
    }

    private static String bounded(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return failure.getClass().getSimpleName();
        }
        return message.length() <= 200 ? message : message.substring(0, 200) + "...";
    }

    // PMD.CloseResource: the executor is closed here; PMD does not recognize a close() on a pattern variable
    // in a guarded try/catch.
    @SuppressWarnings("PMD.CloseResource")
    @Override
    public void close() {
        if (executor instanceof AutoCloseable closeable) {
            try {
                closeable.close();
            } catch (Exception e) {
                log.debug("service session executor did not close cleanly", e);
            }
        }
    }
}
