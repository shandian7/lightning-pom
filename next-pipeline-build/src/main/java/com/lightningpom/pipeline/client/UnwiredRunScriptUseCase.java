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
package com.lightningpom.pipeline.client;

import com.lightningpom.client.RemoteCall;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.protocol.CommandOutput;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Running a stored script on a machine, over HTTP from the asset-operations service.
 *
 * <p>The script library and the command channel both moved to that service, so running a script is that
 * service's work and this port is the pipeline service's way of asking for it.
 *
 * <p>The three entries are three different questions, not three versions of one. {@code run} waits for the
 * machine and answers with the history row and the command result; {@code start} writes the row and answers
 * at once; {@code startTracked} answers with both persistent identities so an orchestrator can link the run
 * to its stage and cancel it later.
 *
 * <p>{@code startTracked} also carries two callbacks, which a request cannot express: the run's terminal
 * state and the output it produced. So the request names an address this service publishes, and the run is
 * tracked under a correlation id that the callbacks carry back - the id is minted before the call goes out,
 * so a callback that arrives before the answer does is still matched to its run.
 */
public final class UnwiredRunScriptUseCase implements RunScriptUseCase {

    /** The service that owns the script library and the command channel. */
    private static final String SERVICE = "asset-operations";

    /** The door that waits for the machine. */
    private static final String RUN = "/internal/run-script-use-case/run";

    /** The door that writes the row and answers at once. */
    private static final String START = "/internal/run-script-use-case/start";

    /** The door that answers with both identities and tracks the run's callbacks. */
    private static final String START_TRACKED = "/internal/run-script-use-case/start-tracked";

    /** Where this service receives the run's callbacks. */
    public static final String CALLBACK_PATH = "/internal/callbacks/run-script-use-case";

    /** The callback the other side makes when the run reaches a terminal state. */
    public static final String TERMINAL_EVENT = "script-run-terminal";

    /** The callback the other side makes for each collected output chunk. */
    public static final String OUTPUT_EVENT = "script-run-output";

    private final RestClient http;
    private final String callbackUrl;
    private final Map<String, TrackedRun> tracked = new ConcurrentHashMap<>();

    /**
     * @param callbackUrl the address the other side calls back on, without the event name
     */
    public UnwiredRunScriptUseCase(RestClient.Builder builder, String baseUrl, String callbackUrl) {
        this.callbackUrl = callbackUrl;
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public ScriptRunOutcome run(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        ScriptRunOutcome outcome = RemoteCall.call(
                SERVICE,
                "RunScriptUseCase.run",
                () -> http.post()
                        .uri(RUN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(headers -> RemoteCall.identify(headers, caller))
                        .body(new RunRequest(
                                caller.id(),
                                caller.tenant().value().toString(),
                                scriptId.toString(),
                                agentId.value().toString(),
                                variables,
                                secretRefs,
                                timeoutMillis,
                                now.toString()))
                        .retrieve()
                        .body(ScriptRunOutcome.class));
        if (outcome == null) {
            throw new IllegalStateException(SERVICE + " answered RunScriptUseCase.run with no outcome");
        }
        return outcome;
    }

    @Override
    public CommandRun start(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now) {
        CommandRun started = RemoteCall.call(
                SERVICE,
                "RunScriptUseCase.start",
                () -> http.post()
                        .uri(START)
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(headers -> RemoteCall.identify(headers, caller))
                        .body(new RunRequest(
                                caller.id(),
                                caller.tenant().value().toString(),
                                scriptId.toString(),
                                agentId.value().toString(),
                                variables,
                                secretRefs,
                                timeoutMillis,
                                now.toString()))
                        .retrieve()
                        .body(CommandRun.class));
        if (started == null) {
            throw new IllegalStateException(SERVICE + " answered RunScriptUseCase.start with no run");
        }
        return started;
    }

    @Override
    @SuppressWarnings("PMD.ExcessiveParameterList")
    public AsyncScriptRun startTracked(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            Instant now,
            Runnable onTerminal,
            CommandOutputSink outputSink) {
        String correlationId = UUID.randomUUID().toString();
        tracked.put(correlationId, new TrackedRun(onTerminal, outputSink));
        try {
            AsyncScriptRun started = RemoteCall.call(
                    SERVICE,
                    "RunScriptUseCase.startTracked",
                    () -> http.post()
                            .uri(START_TRACKED)
                            .contentType(MediaType.APPLICATION_JSON)
                            .headers(headers -> RemoteCall.identify(headers, caller))
                            .body(new TrackedRunRequest(
                                    caller.id(),
                                    caller.tenant().value().toString(),
                                    scriptId.toString(),
                                    agentId.value().toString(),
                                    variables,
                                    secretRefs,
                                    timeoutMillis,
                                    environment,
                                    now.toString(),
                                    callbackUrl,
                                    correlationId))
                            .retrieve()
                            .body(AsyncScriptRun.class));
            if (started == null) {
                throw new IllegalStateException(SERVICE + " answered RunScriptUseCase.startTracked with no run");
            }
            return started;
        } catch (RuntimeException failure) {
            tracked.remove(correlationId);
            return Failures.rethrow(failure);
        }
    }

    /** The other side says the tracked run reached a terminal state. */
    public void terminal(TerminalEvent event) {
        TrackedRun run = tracked.remove(event.correlationId());
        if (run != null && run.onTerminal() != null) {
            run.onTerminal().run();
        }
    }

    /** The other side sends one collected output chunk. */
    public void output(OutputEvent event) {
        TrackedRun run = tracked.get(event.correlationId());
        if (run != null && run.outputSink() != null) {
            run.outputSink().accept(event.output());
        }
    }

    /** The two callbacks a tracked run carries, kept until the run ends. */
    private record TrackedRun(Runnable onTerminal, CommandOutputSink outputSink) {}

    /** The run's request: who asks, which script, on which machine, with what. */
    public record RunRequest(
            String callerId,
            String tenantId,
            String scriptId,
            String agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            String now) {}

    /** The tracked run's request: the run itself plus the address and id its callbacks carry back. */
    public record TrackedRunRequest(
            String callerId,
            String tenantId,
            String scriptId,
            String agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            String now,
            String callbackUrl,
            String correlationId) {}

    /** The terminal callback's body: the correlation id of the run and the command row it ended with. */
    public record TerminalEvent(String correlationId, CommandRun commandRun) {}

    /** The output callback's body: the correlation id of the run and the chunk it produced. */
    public record OutputEvent(String correlationId, CommandOutput output) {}

    @Override
    public String toString() {
        return "RunScriptUseCase[" + SERVICE + "]";
    }
}
