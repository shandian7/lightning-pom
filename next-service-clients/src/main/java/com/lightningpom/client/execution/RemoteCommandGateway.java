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
package com.lightningpom.client.execution;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The command channel, reached over the access gateway's internal door. */
public final class RemoteCommandGateway implements CommandGateway {

    private static final String SERVICE = "access-gateway";

    private final RestClient http;

    public RemoteCommandGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
        try {
            return http.post()
                    .uri("/internal/command-gateway/dispatch")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new DispatchRequest(ref(agent), spec))
                    .retrieve()
                    .body(CommandResult.class);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.commandDispatch("CommandGateway.dispatch", spec, failure));
        }
    }

    @Override
    public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
        try {
            AbortResponse answer = http.post()
                    .uri("/internal/command-gateway/abort")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new AbortRequest(ref(agent), commandId, reason, at.toEpochMilli()))
                    .retrieve()
                    .body(AbortResponse.class);
            String outcome = answer == null ? null : answer.outcome();
            if (outcome == null) {
                throw new IllegalStateException("the abort answer carried no outcome");
            }
            return AbortOutcome.valueOf(outcome);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.commandAbort("CommandGateway.abort", failure));
        }
    }

    @Override
    public void disconnect(AgentId agent, String reason) {
        try {
            http.post()
                    .uri("/internal/command-gateway/disconnect-by-id")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new DisconnectByIdRequest(agent.toString(), reason))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException failure) {
            Failures.rethrow(ExecutionErrorDecoder.commandAbort("CommandGateway.disconnect", failure));
        }
    }

    private static RemoteDockerGateway.AgentRef ref(AgentRecord agent) {
        return new RemoteDockerGateway.AgentRef(
                agent.tenant().toString(), agent.id().toString());
    }

    @Override
    public String toString() {
        return "RemoteCommandGateway[" + SERVICE + "]";
    }

    public record DispatchRequest(RemoteDockerGateway.AgentRef agent, CommandExecutionSpec spec) {}

    public record AbortRequest(
            RemoteDockerGateway.AgentRef agent, String commandId, String reason, long nowEpochMillis) {}

    public record AbortResponse(String outcome) {}

    public record DisconnectByIdRequest(String agentId, String reason) {}
}
