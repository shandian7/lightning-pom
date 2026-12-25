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
package com.lightningpom.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.lightningpom.client.execution.RemoteCommandGateway;
import com.lightningpom.client.execution.RemoteDockerGateway;
import com.lightningpom.client.execution.RemoteFileGateway;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.CommandGateway;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Wire-level checks for the shared client adapters. A single copy of each adapter now serves every service
 * that calls the gateway's internal doors; these requests pin the paths and response shapes those doors owe
 * the shared clients.
 */
class SharedServiceClientsWireTest {

    private static final String BASE = "http://gateway.internal";

    private static AgentRecord agent() {
        return new AgentRecord(
                new AgentId(UUID.randomUUID()),
                new TenantId(UUID.randomUUID()),
                "node-1",
                "ed25519-public-key",
                "1.0.0",
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-01-01T00:01:00Z"),
                null);
    }

    @Test
    void tenantVariableResolverReadsTheResolvedMap() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RemoteTenantVariableResolver resolver = new RemoteTenantVariableResolver(builder, BASE);

        server.expect(requestTo(BASE + "/internal/tenant-variable/resolve"))
                .andRespond(withSuccess("{\"API_URL\":\"https://example.test\"}", MediaType.APPLICATION_JSON));

        assertEquals(Map.of("API_URL", "https://example.test"), resolver.values(new TenantId(UUID.randomUUID())));
        server.verify();
    }

    @Test
    void commandGatewayAbortsAndDisconnects() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RemoteCommandGateway gateway = new RemoteCommandGateway(builder, BASE);
        AgentRecord agent = agent();

        server.expect(requestTo(BASE + "/internal/command-gateway/abort"))
                .andRespond(withSuccess("{\"outcome\":\"SENT\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/command-gateway/disconnect-by-id"))
                .andRespond(withSuccess());

        assertEquals(
                CommandGateway.AbortOutcome.SENT,
                gateway.abort(agent, "cmd-1", "revoked", Instant.parse("2026-01-01T00:02:00Z")));
        gateway.disconnect(agent.id(), "revoked");
        server.verify();
    }

    @Test
    void fileGatewayDrivesBrowseWriteAndCancelDoors() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RemoteFileGateway gateway = new RemoteFileGateway(builder, BASE);
        AgentRecord agent = agent();

        server.expect(requestTo(BASE + "/internal/file-gateway/browse/roots"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/file-gateway/browse/list"))
                .andRespond(withSuccess("{\"entries\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/file-gateway/browse/read-text"))
                .andRespond(withSuccess(
                        "{\"text\":\"hello\",\"sizeBytes\":5,\"truncated\":false,\"binary\":false}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/file-gateway/write/write-text"))
                .andRespond(withSuccess("{\"written\":5}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/file-gateway/write/mkdir")).andRespond(withSuccess());
        server.expect(requestTo(BASE + "/internal/file-gateway/write/rename")).andRespond(withSuccess());
        server.expect(requestTo(BASE + "/internal/file-gateway/write/delete")).andRespond(withSuccess());
        server.expect(requestTo(BASE + "/internal/file-gateway/write/chmod")).andRespond(withSuccess());
        server.expect(requestTo(BASE + "/internal/file-gateway/cancel"))
                .andRespond(withSuccess("{\"cancelled\":true}", MediaType.APPLICATION_JSON));

        assertEquals(List.of(), gateway.roots(agent));
        assertEquals(List.of(), gateway.list(agent, "root", "/", 10).entries());
        assertEquals("hello", gateway.readText(agent, "root", "/a.txt", 0, 10).text());
        assertEquals("5", gateway.writeText(agent, "root", "/a.txt", "hello"));
        gateway.mkdir(agent, "root", "/dir");
        gateway.rename(agent, "root", "/a.txt", "/b.txt");
        gateway.delete(agent, "root", "/b.txt");
        gateway.chmod(agent, "root", "/b.txt", "0644");
        assertEquals(true, gateway.cancel(agent, "tr-1", "operator"));
        server.verify();
    }

    @Test
    void dockerGatewayDrivesListingAndActionDoors() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        RemoteDockerGateway gateway = new RemoteDockerGateway(builder, BASE);
        AgentRecord agent = agent();

        server.expect(requestTo(BASE + "/internal/docker-gateway/containers"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/docker-gateway/images"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/docker-gateway/networks"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/docker-gateway/volumes"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/swarm-gateway/nodes"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/swarm-gateway/services"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/swarm-gateway/tasks"))
                .andRespond(withSuccess("{\"items\":[],\"truncated\":false}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/internal/docker-gateway/act")).andRespond(withSuccess());
        server.expect(requestTo(BASE + "/internal/docker-gateway/remove-image")).andRespond(withSuccess());

        assertEquals(List.of(), gateway.containers(agent).items());
        assertEquals(List.of(), gateway.images(agent).items());
        assertEquals(List.of(), gateway.networks(agent).items());
        assertEquals(List.of(), gateway.volumes(agent).items());
        assertEquals(List.of(), gateway.nodes(agent).items());
        assertEquals(List.of(), gateway.services(agent).items());
        assertEquals(List.of(), gateway.tasks(agent).items());
        gateway.act(agent, com.lightningpom.protocol.DockerContainerAction.RESTART, "c-1", false);
        gateway.removeImage(agent, "img:1", false);
        server.verify();
    }
}
