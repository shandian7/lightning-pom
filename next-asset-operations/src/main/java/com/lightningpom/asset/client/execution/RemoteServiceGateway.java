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
package com.lightningpom.asset.client.execution;

import com.lightningpom.client.execution.ExecutionErrorDecoder;
import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.port.ServiceGateway;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.protocol.ServiceAction;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.util.List;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Service definitions and actions, reached over the access gateway's internal door. */
public final class RemoteServiceGateway implements ServiceGateway {

    private final RestClient http;

    public RemoteServiceGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public void deliverDefinition(AgentRecord agent, ServiceDefinitionPayload payload) {
        postVoid(
                "ServiceGateway.deliverDefinition",
                "/internal/service-gateway/deliver-definition",
                new DeliverDefinitionRequest(ref(agent), payload));
    }

    @Override
    public void deleteDefinition(AgentRecord agent, String serviceId, long version) {
        postVoid(
                "ServiceGateway.deleteDefinition",
                "/internal/service-gateway/delete-definition",
                new DeleteDefinitionRequest(ref(agent), serviceId, version));
    }

    @Override
    public void deliverSnapshot(AgentRecord agent, List<String> serviceIds) {
        postVoid(
                "ServiceGateway.deliverSnapshot",
                "/internal/service-gateway/deliver-snapshot",
                new DeliverSnapshotRequest(ref(agent), serviceIds));
    }

    @Override
    public void control(AgentRecord agent, String serviceId, ServiceAction action) {
        postVoid(
                "ServiceGateway.control",
                "/internal/service-gateway/control",
                new ControlRequest(ref(agent), serviceId, action));
    }

    @Override
    public ServiceLogTail tailLogs(AgentRecord agent, String serviceId, int tailLines) {
        try {
            return http.post()
                    .uri("/internal/service-gateway/tail-logs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new TailLogsRequest(ref(agent), serviceId, tailLines))
                    .retrieve()
                    .body(ServiceLogTail.class);
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.service("ServiceGateway.tailLogs", failure));
        }
    }

    @Override
    public int clearLogs(AgentRecord agent, String serviceId) {
        try {
            Cleared answer = http.post()
                    .uri("/internal/service-gateway/clear-logs")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ClearLogsRequest(ref(agent), serviceId))
                    .retrieve()
                    .body(new ParameterizedTypeReference<Cleared>() {});
            return answer == null ? 0 : answer.files();
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.service("ServiceGateway.clearLogs", failure));
        }
    }

    private void postVoid(String operation, String path, Object body) {
        try {
            http.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException failure) {
            Failures.rethrow(ExecutionErrorDecoder.service(operation, failure));
        }
    }

    private static RemoteDockerGateway.AgentRef ref(AgentRecord agent) {
        return new RemoteDockerGateway.AgentRef(
                agent.tenant().toString(), agent.id().toString());
    }

    public record DeliverDefinitionRequest(RemoteDockerGateway.AgentRef agent, ServiceDefinitionPayload payload) {}

    public record DeleteDefinitionRequest(RemoteDockerGateway.AgentRef agent, String serviceId, long version) {}

    public record DeliverSnapshotRequest(RemoteDockerGateway.AgentRef agent, List<String> serviceIds) {}

    public record ControlRequest(RemoteDockerGateway.AgentRef agent, String serviceId, ServiceAction action) {}

    public record TailLogsRequest(RemoteDockerGateway.AgentRef agent, String serviceId, int tailLines) {}

    public record ClearLogsRequest(RemoteDockerGateway.AgentRef agent, String serviceId) {}

    public record Cleared(int files) {}
}
