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
package com.lightningpom.asset.client;

import com.lightningpom.controlplane.session.ServiceSessionListener;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The agent session broker, reached over HTTP in the service that owns the socket and the handshake.
 *
 * <p>A listener cannot travel in a request body: it is behaviour, not data. So this client registers the
 * address the broker should call back on, and the module publishes a small controller that receives those
 * calls and hands them to the listener the platform wired here.
 *
 * <p>The callback base is the deployment's own address plus {@link #CALLBACK_PATH}, and the broker appends
 * the event name to it: {@code authenticated} and {@code runtime-report} are the two events this service
 * domain hooks.
 *
 * <p>The registration is retried rather than refused. It happens while the context is being built, and a
 * peer that is not up yet must not keep this service from starting: the listener is kept here either way,
 * so a registration that lands later still has something to call.
 */
public final class RemoteAgentSessionBroker implements AgentSessionBroker, AutoCloseable {

    /** The service that owns the agent sessions. */
    private static final String SERVICE = "access-gateway";

    /** Where this service receives the broker's callbacks. */
    public static final String CALLBACK_PATH = "/internal/callbacks/agent-session-broker";

    /** How long the registration waits before it is tried again. */
    private static final long RETRY_SECONDS = 30L;

    private final RestClient http;
    private final String baseUrl;
    private final String callbackUrl;
    private final ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("agent-session-broker-", 0).factory());
    private volatile ServiceSessionListener listener = ServiceSessionListener.disabled();

    /**
     * @param callbackUrl the address the broker calls back on, without the event name
     */
    public RemoteAgentSessionBroker(RestClient.Builder builder, String baseUrl, String callbackUrl) {
        this.baseUrl = baseUrl;
        this.callbackUrl = callbackUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void serviceListener(ServiceSessionListener listener) {
        this.listener = listener == null ? ServiceSessionListener.disabled() : listener;
        register();
    }

    /** The callback the broker makes when an agent has proved who it is. */
    public void authenticated(TenantId tenant, AgentId agentId) {
        listener.authenticated(tenant, agentId);
    }

    /** The callback the broker makes for a runtime report an agent sent on its own. */
    public void runtimeReport(TenantId tenant, ServiceRuntimeReport report) {
        listener.runtimeReport(tenant, report);
    }

    private void register() {
        try {
            http.post()
                    .uri("/internal/agent-session-broker/service-listener")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new AgentSessionListenerRequest(callbackUrl))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException refused) {
            System.getLogger(RemoteAgentSessionBroker.class.getName())
                    .log(
                            System.Logger.Level.ERROR,
                            "the agent session broker could not be registered; it will be tried again",
                            refused);
            retries.schedule(this::register, RETRY_SECONDS, TimeUnit.SECONDS);
        }
    }

    /** Stops the retry loop when the context closes. */
    @Override
    public void close() {
        retries.shutdownNow();
    }

    @Override
    public String toString() {
        return "RemoteAgentSessionBroker[" + baseUrl + "]";
    }
}
