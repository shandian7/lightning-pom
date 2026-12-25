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
package com.lightningpom.asset.controlplane.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.lightningpom.ai.client.McpAssetClient;
import com.lightningpom.ai.client.McpMetricsClient;
import com.lightningpom.ai.client.McpPipelineCatalogClient;
import com.lightningpom.ai.client.McpPipelineRunClient;
import com.lightningpom.ai.controlplane.mcp.McpProtocol;
import com.lightningpom.ai.controlplane.mcp.McpToolRegistry;
import com.lightningpom.audit.core.usecase.RecordingAudit;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ListAssetsUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ReadAuditChainUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class McpToolRegistryTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void publishesTheReadOnlyToolsetWithStrictSchemas() {
        McpToolRegistry registry = fixture().registry();

        assertEquals(12, registry.tools().size());
        assertTrue(registry.tools().stream().anyMatch(tool -> tool.name().equals("list_assets")));
        assertTrue(registry.tools().stream().anyMatch(tool -> tool.name().equals("query_audit")));
        assertTrue(registry.tools().stream()
                .allMatch(tool -> Boolean.FALSE.equals(tool.inputSchema().get("additionalProperties"))));
        assertTrue(registry.tools().stream().allMatch(tool -> tool.inputSchema().containsKey("required")));
    }

    @Test
    void delegatesOneToolToItsUseCaseAndAuditsTheCall() {
        Fixture fixture = fixture();
        Principal caller = caller();

        McpProtocol.CallResult result = fixture.registry().call("list_assets", caller, "mcp:cursor", Map.of("size", 5));

        assertFalse(result.isError());
        verify(fixture.assets()).page(eq(caller), isNull(), any(PageRequest.class));
        assertEquals(1, fixture.audit().events.size());
        AuditEvent event = fixture.audit().events.get(0);
        assertEquals("mcp.call", event.action());
        assertEquals("mcp:cursor", event.actor());
        assertTrue(event.detail().contains("tool=list_assets"));
        assertTrue(event.detail().contains("status=OK"));
    }

    @Test
    void everyToolDelegatesToItsUseCase() {
        Fixture fixture = fixture();
        Principal caller = caller();
        String id = UUID.randomUUID().toString();

        call(fixture, caller, "get_asset_detail", Map.of("assetId", id));
        call(fixture, caller, "list_scripts", Map.of());
        call(fixture, caller, "get_script", Map.of("scriptId", id));
        call(fixture, caller, "list_pipelines", Map.of());
        call(fixture, caller, "get_pipeline_run", Map.of("runId", id));
        call(fixture, caller, "tail_stage_log", Map.of("runId", id, "stageRunId", id));
        call(fixture, caller, "tail_service_log", Map.of("serviceId", id));
        call(fixture, caller, "list_services", Map.of());
        call(fixture, caller, "docker_list", Map.of("agentId", id));
        call(
                fixture,
                caller,
                "node_metrics",
                Map.of("agentId", id, "from", "2026-12-05T09:00:00Z", "to", "2026-12-05T10:00:00Z"));
        call(fixture, caller, "query_audit", Map.of());

        verify(fixture.asset()).getAsset(eq(caller), eq(UUID.fromString(id)));
        verify(fixture.asset()).listScripts(eq(caller), any(), any(PageRequest.class));
        verify(fixture.asset()).getScript(eq(caller), eq(UUID.fromString(id)));
        verify(fixture.pipelines()).listPipelines(eq(caller), eq(TENANT), any(PageRequest.class));
        verify(fixture.pipelineView()).viewRun(eq(caller), eq(TENANT), eq(UUID.fromString(id)));
        verify(fixture.pipelineView())
                .tailStageLog(
                        eq(caller), eq(TENANT), eq(UUID.fromString(id)), eq(UUID.fromString(id)), eq(0L), eq(100));
        verify(fixture.asset()).readServiceLogs(eq(caller), eq(TENANT), eq(UUID.fromString(id)), eq(100));
        verify(fixture.asset()).listServices(eq(caller), eq(TENANT), any(PageRequest.class));
        verify(fixture.containers()).list(eq(caller), eq(TENANT), any());
        verify(fixture.metrics()).readHistory(eq(caller), eq(TENANT), any(), any(), any(), any(), any());
        verify(fixture.auditChain()).read(eq(caller), eq(TENANT), eq(0L), eq(50));
        assertEquals(11, fixture.audit().events.size());
    }

    private static void call(Fixture fixture, Principal caller, String name, Map<String, Object> args) {
        assertFalse(fixture.registry().call(name, caller, "mcp:cursor", args).isError(), name);
    }

    @Test
    void refusesAnUnknownToolWithoutCallingOut() {
        Fixture fixture = fixture();

        McpProtocol.CallResult result = fixture.registry().call("drop_database", caller(), "mcp:cursor", Map.of());

        assertTrue(result.isError());
        assertTrue(fixture.audit().events.isEmpty());
    }

    private static Principal caller() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));
    }

    private static Fixture fixture() {
        RecordingAudit audit = new RecordingAudit();
        ListAssetsUseCase assets = mock(ListAssetsUseCase.class);
        McpAssetClient asset = mock(McpAssetClient.class);
        McpPipelineCatalogClient pipelines = mock(McpPipelineCatalogClient.class);
        McpPipelineRunClient pipelineView = mock(McpPipelineRunClient.class);
        ListDockerContainersUseCase containers = mock(ListDockerContainersUseCase.class);
        McpMetricsClient metrics = mock(McpMetricsClient.class);
        ReadAuditChainUseCase auditChain = mock(ReadAuditChainUseCase.class);
        McpToolRegistry registry = new McpToolRegistry(
                assets,
                asset,
                pipelines,
                pipelineView,
                containers,
                metrics,
                auditChain,
                audit,
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
        return new Fixture(registry, assets, asset, pipelines, pipelineView, containers, metrics, auditChain, audit);
    }

    private record Fixture(
            McpToolRegistry registry,
            ListAssetsUseCase assets,
            McpAssetClient asset,
            McpPipelineCatalogClient pipelines,
            McpPipelineRunClient pipelineView,
            ListDockerContainersUseCase containers,
            McpMetricsClient metrics,
            ReadAuditChainUseCase auditChain,
            RecordingAudit audit) {}

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
