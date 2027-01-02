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
package com.lightningpom.contract.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The HTTP surface, pinned as a list instead of trusted as a habit.
 *
 * <p>A route added quietly is the failure this guards: the handoff walks the surface in §2, and that walkthrough is
 * what an operator gets pointed at, so an endpoint that exists in code and not in prose becomes a lie somebody
 * repeats. A route renamed quietly is the other half — the caller gets no compile error, only a 404, which is why
 * the route inventory records the distinction between {@code /api/v1/password} and the real
 * {@code /api/v1/session/password}.
 *
 * <p>When this reddens, both places change in the same commit: the list below and the handoff's §2. The list was
 * written by reading the annotations of every controller in this package, so it is the surface rather than a copy
 * of a document that might have drifted with it.
 *
 * <p>Not covered: the agent's WebSocket endpoint. It is registered in {@code WebSocketRegistrationConfiguration}
 * rather than annotated, and sessions assert it where they are tested.
 */
class RestSurfaceInventoryTest {

    /** Every route on the operator surface, each named by its verb and its resolved path. */
    private static final Set<String> EXPECTED = Set.of(
            "DELETE /api/v1/agents/{agentId}",
            "GET /api/v1/agents/{agentId}/metrics/history",
            "DELETE /api/v1/agents/{agentId}/transfers/{transferId}",
            "DELETE /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
            "DELETE /api/v1/assets/{assetId}/files",
            "DELETE /api/v1/assets/{id}",
            "DELETE /api/v1/docker-registries/{id}",
            "DELETE /api/v1/git-repositories/{id}",
            "DELETE /api/v1/invitations/{invitationId}",
            "DELETE /api/v1/sessions/{sessionId}",
            "GET /api/v1/agents",
            "GET /api/v1/agents/{agentId}/files/content",
            "GET /api/v1/agents/{agentId}/transfers",
            "GET /api/v1/agents/{agentId}/commands",
            "GET /api/v1/agents/{agentId}/commands/runs/{runId}",
            "GET /api/v1/agents/{agentId}/commands/{commandId}/instruction",
            "GET /api/v1/agents/{agentId}/docker/containers",
            "GET /api/v1/agents/{agentId}/docker/containers/{containerId}/logs",
            "GET /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}",
            "GET /api/v1/agents/{agentId}/docker/images",
            "GET /api/v1/agents/{agentId}/docker/networks",
            "GET /api/v1/agents/{agentId}/docker/volumes",
            "GET /api/v1/agents/{agentId}/docker/swarm/nodes",
            "GET /api/v1/agents/{agentId}/docker/swarm/services",
            "GET /api/v1/agents/{agentId}/docker/swarm/tasks",
            "GET /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/logs",
            "GET /api/v1/agents/{agentId}/docker/swarm/tasks/{taskId}/logs",
            "GET /api/v1/agents/{agentId}/docker/images/pulls/{pullId}",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/start",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/stop",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/restart",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/pause",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/unpause",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/remove",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/exec",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/input",
            "POST /api/v1/agents/{agentId}/docker/containers/{containerId}/exec/{execId}/close",
            "POST /api/v1/agents/{agentId}/docker/images/pull",
            "POST /api/v1/agents/{agentId}/docker/images/remove",
            "POST /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/remove",
            "POST /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}/image",
            "POST /api/v1/agents/{agentId}/docker/swarm/services",
            "PUT /api/v1/agents/{agentId}/docker/swarm/services/{serviceId}",
            "POST /api/v1/agents/{agentId}/docker/swarm/init",
            "POST /api/v1/agents/{agentId}/docker/swarm/join",
            "POST /api/v1/agents/{agentId}/docker/swarm/leave",
            "POST /api/v1/agents/{agentId}/docker/swarm/nodes/{nodeId}/remove",
            "PUT /api/v1/agents/{agentId}/docker/swarm/nodes/{nodeId}",
            "GET /api/v1/assets",
            "GET /api/v1/assets/{assetId}/files",
            "GET /api/v1/assets/{assetId}/files/content",
            "GET /api/v1/assets/{assetId}/files/text",
            "GET /api/v1/assets/{id}",
            "POST /api/v1/assets/{assetId}/files",
            "POST /api/v1/assets/{assetId}/files/chmod",
            "POST /api/v1/assets/{assetId}/files/compress",
            "POST /api/v1/assets/{assetId}/files/extract",
            "POST /api/v1/assets/{assetId}/files/mkdir",
            "POST /api/v1/assets/{assetId}/files/rename",
            "PUT /api/v1/assets/{assetId}/files/text",
            "GET /api/v1/me/events",
            "GET /api/v1/me/permissions",
            "GET /api/v1/menus",
            "GET /api/v1/platform/admins",
            "POST /api/v1/platform/admins",
            "DELETE /api/v1/platform/admins/{userId}",
            "GET /api/v1/platform/tenants",
            "POST /api/v1/platform/tenants",
            "GET /api/v1/platform/credentials/keyring",
            "POST /api/v1/platform/credentials/keyring/rotate",
            "PUT /api/v1/platform/tenants/{tenantId}/status",
            "GET /api/v1/roles",
            "POST /api/v1/roles",
            "PUT /api/v1/roles/{roleId}",
            "DELETE /api/v1/roles/{roleId}",
            "GET /api/v1/members/{userId}/roles",
            "PUT /api/v1/members/{userId}/roles",
            "POST /api/v1/me/oidc-bind",
            "GET /api/v1/audit",
            "GET /api/v1/audit/health",
            "GET /api/v1/audit/tail",
            "GET /api/v1/audit/trail",
            "GET /api/v1/csrf",
            "GET /api/v1/docker-registries",
            "GET /api/v1/alert-channels",
            "GET /api/v1/alert-rules",
            "GET /api/v1/alert-events",
            "GET /api/v1/alert-deliveries",
            "GET /api/v1/alerts/summary",
            "GET /api/v1/system/backups",
            "GET /api/v1/system/info",
            "GET /api/v1/system/certificates",
            "GET /api/v1/command-batches",
            "POST /api/v1/command-batches",
            "GET /api/v1/command-batches/{id}",
            "POST /api/v1/command-batches/{id}/cancel",
            "POST /api/v1/system/certificates",
            "DELETE /api/v1/system/certificates/{id}",
            "GET /api/v1/system/config",
            "PUT /api/v1/system/config",
            "POST /api/v1/system/backups",
            "DELETE /api/v1/system/backups/{id}",
            "POST /api/v1/system/backups/{id}/restore",
            "GET /api/v1/git-repositories",
            "GET /api/v1/invitations",
            "GET /api/v1/login/tenants",
            "GET /api/v1/oidc/status",
            "GET /api/v1/oidc/authorize",
            "GET /api/v1/oidc/callback",
            "GET /api/v1/ops/summary",
            "GET /api/v1/ops/watch",
            "GET /api/v1/session",
            "GET /api/v1/session/mfa",
            "POST /api/v1/session/mfa/activate",
            "POST /api/v1/session/mfa/disable",
            "POST /api/v1/session/mfa/enroll",
            "POST /api/v1/session/mfa/verify",
            "GET /api/v1/sessions",
            "GET /api/v1/tenants",
            "GET /api/v1/tenants/members",
            "GET /api/v1/tenants/members/former",
            "GET /api/v1/tenants/self-serve",
            "GET /api/v1/ai/config",
            "POST /api/v1/ai/chat",
            "GET /api/v1/ai/providers",
            "POST /api/v1/ai/providers",
            "PUT /api/v1/ai/providers/{id}",
            "DELETE /api/v1/ai/providers/{id}",
            "PUT /api/v1/ai/providers/{id}/credential",
            "DELETE /api/v1/ai/providers/{id}/credential",
            "POST /api/v1/ai/providers/{id}/check",
            "PUT /api/v1/ai/providers/sort",
            "GET /api/v1/ai/models",
            "POST /api/v1/ai/models",
            "PUT /api/v1/ai/models/{id}",
            "DELETE /api/v1/ai/models/{id}",
            "PUT /api/v1/ai/models/{id}/preference",
            "PUT /api/v1/ai/models/sort",
            "POST /api/v1/mcp",
            "GET /api/v1/mcp-clients",
            "POST /api/v1/mcp-clients",
            "DELETE /api/v1/mcp-clients/{id}",
            "POST /api/v1/mcp-clients/{id}/test",
            "GET /api/v1/mcp-servers",
            "GET /api/v1/mcp-servers/selectable",
            "GET /api/v1/mcp-servers/{id}",
            "GET /api/v1/mcp-servers/{id}/tools",
            "POST /api/v1/mcp-servers",
            "POST /api/v1/mcp-servers/{id}/test",
            "POST /api/v1/mcp-servers/{id}/tools/sync",
            "POST /api/v1/mcp-servers/{id}/tools/{toolId}/review",
            "PUT /api/v1/mcp-servers/{id}",
            "DELETE /api/v1/mcp-servers/{id}",
            "GET /api/v1/kb/datasets",
            "POST /api/v1/kb/datasets",
            "PUT /api/v1/kb/datasets/{id}",
            "DELETE /api/v1/kb/datasets/{id}",
            "GET /api/v1/kb/documents",
            "POST /api/v1/kb/documents",
            "DELETE /api/v1/kb/documents/{id}",
            "GET /api/v1/kb/documents/{id}/chunks",
            "POST /api/v1/kb/search",
            "POST /api/v1/agent/enrollment",
            "POST /api/v1/agents/{agentId}/commands",
            "POST /api/v1/agents/{agentId}/commands/{commandId}/abort",
            "POST /api/v1/agents/{agentId}/files",
            "GET /api/v1/agent-labels",
            "GET /api/v1/agents/{agentId}/labels",
            "PUT /api/v1/agents/{agentId}/labels/{key}",
            "DELETE /api/v1/agents/{agentId}/labels/{key}",
            "GET /api/v1/ops/usage",
            "POST /api/v1/agents/{agentId}/upgrade/precheck",
            "POST /api/v1/agents/{agentId}/upgrade",
            "GET /api/v1/agents/{agentId}/upgrade/target",
            "GET /api/v1/agents/{agentId}/upgrades",
            "GET /api/v1/ops/upgrades",
            "GET /api/v1/ops/upgrades/page",
            "GET /api/v1/ops/agents",
            "GET /api/v1/ops/agents/page",
            "GET /api/v1/agents/{agentId}/files/roots",
            "GET /api/v1/agents/{agentId}/files/browse",
            "GET /api/v1/agents/{agentId}/files/text",
            "PUT /api/v1/agents/{agentId}/files/text",
            "POST /api/v1/agents/{agentId}/files/mkdir",
            "POST /api/v1/agents/{agentId}/files/rename",
            "POST /api/v1/agents/{agentId}/files/chmod",
            "DELETE /api/v1/agents/{agentId}/files",
            "POST /api/v1/scripts",
            "GET /api/v1/scripts",
            "GET /api/v1/scripts/{id}",
            "PUT /api/v1/scripts/{id}",
            "DELETE /api/v1/scripts/{id}",
            "POST /api/v1/scripts/{id}/run",
            "GET /api/v1/scripts/{id}/runs",
            "GET /api/v1/scripts/{id}/runs/{runId}",
            "POST /api/v1/scripts/{id}/triggers",
            "GET /api/v1/scripts/{id}/triggers",
            "DELETE /api/v1/scripts/{id}/triggers/{triggerId}",
            "POST /api/v1/script-triggers/run",
            "POST /api/v1/build-triggers/run",
            "POST /api/v1/build-configs/{configId}/triggers",
            "GET /api/v1/build-configs/{configId}/triggers",
            "DELETE /api/v1/build-configs/{configId}/triggers/{triggerId}",
            "GET /api/v1/tenant-variables",
            "PUT /api/v1/tenant-variables/{key}",
            "DELETE /api/v1/tenant-variables/{key}",
            "GET /api/v1/services",
            "GET /api/v1/services/{id}",
            "POST /api/v1/services",
            "PUT /api/v1/services/{id}",
            "DELETE /api/v1/services/{id}",
            "POST /api/v1/services/{id}/start",
            "POST /api/v1/services/{id}/stop",
            "POST /api/v1/services/{id}/restart",
            "GET /api/v1/services/{id}/logs",
            "DELETE /api/v1/services/{id}/logs",
            "POST /api/v1/assets",
            "POST /api/v1/assets/{id}/host-key/reset",
            "POST /api/v1/assets/{id}/probe",
            "POST /api/v1/assets/{id}/terminal-ticket",
            "POST /api/v1/docker-registries",
            "POST /api/v1/alert-channels",
            "POST /api/v1/alert-channels/{channelId}/test",
            "POST /api/v1/alert-rules",
            "POST /api/v1/alert-rules/{ruleId}/silence",
            "POST /api/v1/alert-rules/{ruleId}/preview",
            "POST /api/v1/alert-deliveries/{deliveryId}/resend",
            "POST /api/v1/git-repositories",
            "POST /api/v1/runner/enrollment",
            "POST /api/v1/build-configs",
            "PUT /api/v1/build-configs/{id}",
            "GET /api/v1/build-configs",
            "DELETE /api/v1/build-configs/{id}",
            "POST /api/v1/build-configs/{configId}/runs",
            "GET /api/v1/build-configs/{configId}/runs",
            "GET /api/v1/build-configs/{configId}/runs/{runId}",
            "DELETE /api/v1/build-configs/{configId}/runs/{runId}",
            "POST /api/v1/build-configs/{configId}/runs/{runId}/releases",
            "GET /api/v1/build-configs/{configId}/runs/{runId}/releases",
            "GET /api/v1/build-configs/{configId}/runs/{runId}/releases/{releaseId}",
            "GET /api/v1/build-configs/{configId}/runs/{runId}/releases/{releaseId}/steps",
            "GET /api/v1/build-configs/{configId}/releases",
            "POST /api/v1/build-releases/{id}/cancel",
            "POST /api/v1/build-releases/{id}/rollback",
            "GET /api/v1/build-releases/{id}/rollbacks",
            "PUT /api/v1/build-configs/{configId}/hook",
            "DELETE /api/v1/build-configs/{configId}/hook",
            "POST /api/v1/build-hooks/{configId}",
            "POST /api/v1/enrollment-codes",
            "POST /api/v1/invitations",
            "POST /api/v1/invitations/accept",
            "POST /api/v1/login",
            "POST /api/v1/session/password",
            "POST /api/v1/tenants",
            "POST /api/v1/tenants/members",
            "POST /api/v1/tenants/members/revoke",
            "POST /api/v1/tenants/select",
            "POST /api/v1/users",
            "POST /api/v1/users/disable",
            "POST /api/v1/users/enable",
            "POST /api/v1/users/mfa/reset",
            "POST /api/v1/users/oidc/unbind",
            "POST /api/v1/users/password/reset",
            "PUT /api/v1/assets/{id}",
            "PUT /api/v1/alert-channels/{channelId}",
            "PUT /api/v1/alert-rules/{ruleId}",
            "DELETE /api/v1/alert-channels/{channelId}",
            "DELETE /api/v1/alert-rules/{ruleId}",
            "GET /api/v1/updates/check",
            "GET /api/v1/updates/jobs",
            "GET /api/v1/updates/jobs/{id}",
            "POST /api/v1/updates/platform/jobs",
            // The pipeline surface: definitions, their runs, and the run detail the console reads.
            "POST /api/v1/pipelines",
            "POST /api/v1/pipelines/import",
            "GET /api/v1/pipelines",
            "GET /api/v1/pipelines/{id}",
            "GET /api/v1/pipelines/{id}/export",
            "PUT /api/v1/pipelines/{id}",
            "PATCH /api/v1/pipelines/{id}",
            "GET /api/v1/pipelines/{id}/revisions",
            "GET /api/v1/pipelines/{id}/revisions/{version}",
            "POST /api/v1/pipelines/{id}/revisions/{version}/restore",
            "POST /api/v1/pipelines/{id}/simulate",
            "POST /api/v1/pipelines/{id}/validate",
            "POST /api/v1/pipelines/{id}/upgrade-format",
            "POST /api/v1/pipelines/{id}/copy",
            "DELETE /api/v1/pipelines/{id}",
            "POST /api/v1/pipelines/{id}/runs",
            "GET /api/v1/pipelines/{id}/runs",
            "GET /api/v1/pipelines/{id}/chains",
            "POST /api/v1/pipelines/{id}/chains",
            "PATCH /api/v1/pipeline-chains/{chainId}",
            "DELETE /api/v1/pipeline-chains/{chainId}",
            "GET /api/v1/pipeline-chains/{chainId}/events",
            "GET /api/v1/pipeline-grants",
            "POST /api/v1/pipeline-grants",
            "POST /api/v1/pipeline-grants/{grantId}/approve",
            "POST /api/v1/pipeline-grants/{grantId}/revoke",
            "GET /api/v1/cross-tenant-invites/mine",
            "POST /api/v1/cross-tenant-invites",
            "POST /api/v1/cross-tenant-invites/preview",
            "POST /api/v1/cross-tenant-invites/redeem",
            "POST /api/v1/cross-tenant-invites/{id}/revoke",
            "POST /api/v1/pipeline-templates/{templateId}/shares",
            "GET /api/v1/pipeline-template-shares",
            "POST /api/v1/pipeline-template-shares/{shareId}/approve",
            "POST /api/v1/pipeline-template-shares/{shareId}/revoke",
            "GET /api/v1/pipeline-runs",
            "GET /api/v1/pipeline-runs/{runId}",
            "GET /api/v1/pipeline-runs/{runId}/chain-events",
            "GET /api/v1/pipeline-runs/{runId}/graph",
            "GET /api/v1/pipeline-runs/{runId}/stages",
            "GET /api/v1/pipeline-runs/{runId}/stages/{stageRunId}/logs",
            "GET /api/v1/pipeline-runs/{runId}/artifacts",
            "GET /api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/manifest",
            "GET /api/v1/pipeline-runs/{runId}/artifacts/{artifactId}/download",
            "POST /api/v1/pipeline-runs/{runId}/cancel",
            "POST /api/v1/pipeline-runs/{runId}/rerun",
            "POST /api/v1/pipeline-runs/{runId}/retry",
            "POST /api/v1/pipeline-runs/{runId}/stages/{stageRunId}/retry",
            "POST /api/v1/pipeline-runs/{runId}/pause",
            "POST /api/v1/pipeline-runs/{runId}/resume",
            "POST /api/v1/pipeline-runs/{runId}/stages/{stageRunId}/approve",
            "POST /api/v1/pipeline-runs/{runId}/stages/{stageRunId}/reject",
            "POST /api/v1/pipeline-runs/{runId}/approvals/{approvalId}/approve",
            "POST /api/v1/pipeline-runs/{runId}/approvals/{approvalId}/reject",
            "GET /api/v1/pipelines/{id}/triggers",
            "POST /api/v1/pipelines/{id}/triggers",
            "PATCH /api/v1/pipeline-triggers/{triggerId}",
            "DELETE /api/v1/pipeline-triggers/{triggerId}",
            "PUT /api/v1/pipelines/{id}/triggers/cron",
            "DELETE /api/v1/pipelines/{id}/triggers/cron",
            "PUT /api/v1/pipelines/{id}/triggers/hook",
            "DELETE /api/v1/pipelines/{id}/triggers/hook",
            "POST /api/v1/pipelines/{id}/triggers/hook/rotate-secret",
            "POST /api/v1/pipeline-hooks/{hookId}",
            "POST /api/v1/pipelines/{id}/templates",
            "GET /api/v1/pipeline-templates",
            "POST /api/v1/pipeline-templates",
            "GET /api/v1/pipeline-templates/{templateId}",
            "PUT /api/v1/pipeline-templates/{templateId}",
            "DELETE /api/v1/pipeline-templates/{templateId}",
            "POST /api/v1/pipeline-templates/{templateId}/instantiate",
            "GET /api/v1/pipeline-admin/limits",
            "PUT /api/v1/pipeline-admin/limits",
            "GET /api/v1/pipeline-admin/queue",
            "POST /api/v1/pipeline-admin/queue/{queueItemId}/admit",
            "POST /api/v1/pipeline-admin/queue/{queueItemId}/expire",
            "GET /api/v1/ip-geo",
            "POST /api/v1/ip-geo/import",
            "POST /api/v1/ip-geo/update",
            "GET /api/v1/monitor-items",
            "POST /api/v1/monitor-items",
            "GET /api/v1/monitor-items/{itemId}",
            "PUT /api/v1/monitor-items/{itemId}",
            "DELETE /api/v1/monitor-items/{itemId}",
            "GET /api/v1/monitor-items/{itemId}/checks",
            "GET /api/v1/monitor-items/{itemId}/notifications");

    @Test
    void theHttpSurfaceIsExactlyTheWalkedThroughList() {
        assertEquals(EXPECTED, new TreeSet<>(routesOf(controllers())));
    }

    /**
     * Discovery drives the check, so a controller added to this package cannot slip past a hand-written list.
     * The list below is the second guard: it says which controllers the inventory expects to find, so renaming or
     * moving one is visible instead of silently shrinking the surface.
     */
    @Test
    void everyControllerInThePackageIsKnownToThisInventory() {
        Set<String> expected = Set.of(
                "AgentController",
                "AiController",
                "AgentLabelController",
                "AgentUpgradeController",
                "AgentEnrollmentController",
                "AssetController",
                "AssetFileController",
                "ScriptController",
                "ScriptTriggerReceiverController",
                "ServiceController",
                "SwarmController",
                "AuditController",
                "CommandController",
                "DockerController",
                "DockerRegistryController",
                "AlertChannelController",
                "AlertRuleController",
                "AlertEventController",
                "AlertDeliveryController",
                "AlertSummaryController",
                "SystemBackupController",
                "SystemController",
                "SystemCertificateController",
                "CommandBatchController",
                "GitRepositoryController",
                "RunnerEnrollmentController",
                "BuildConfigController",
                "BuildHookController",
                "BuildHookReceiverController",
                "BuildTriggerController",
                "BuildTriggerReceiverController",
                "BuildRunController",
                "BuildReleaseController",
                "BuildReleaseCancelController",
                "BuildReleaseRollbackController",
                "EnrollmentCodeController",
                "FileController",
                "InvitationController",
                "LoginTenantController",
                "OpsController",
                "OwnAccountTrailController",
                "McpController",
                "McpClientController",
                "McpServerController",
                "KbController",
                "MenuController",
                "PermissionController",
                "PlatformAdminController",
                "PlatformTenantController",
                "CredentialKeyringController",
                "RoleController",
                "SessionController",
                "MfaController",
                "OidcController",
                "TenantController",
                "TenantVariableController",
                "TransferController",
                "UpdatesController",
                "UserController",
                "PipelineController",
                "PipelineRevisionController",
                "PipelineChainController",
                "PipelineGrantController",
                "CrossTenantInviteController",
                "PipelineRunController",
                "PipelineArtifactController",
                "PipelineTriggerController",
                "PipelineTriggerResourceController",
                "PipelineHookReceiverController",
                "PipelineTemplateController",
                "PipelineTemplateShareController",
                "DockerExecController",
                "SwarmClusterController",
                "PipelineQuotaController",
                "IpGeoController",
                "MonitorController");

        assertEquals(
                expected,
                controllers().stream().map(Class::getSimpleName).collect(TreeSet::new, Set::add, Set::addAll));
    }

    @Test
    void theScanFoundASurfaceWorthTrusting() {
        List<String> routes = routesOf(controllers());

        assertTrue(
                routes.size() >= 25,
                () -> "found only " + routes.size() + " routes; the scan is broken, the surface is not");
        assertEquals(
                routes.size(),
                new TreeSet<>(routes).size(),
                "one route was produced twice, so deleting another could go unnoticed: " + routes);
    }

    /** Each service exposes its console surface under its own controlplane.controller package. */
    private static final List<String> CONTROLLER_PACKAGES = List.of(
            "com.lightningpom.gateway.controlplane.controller",
            "com.lightningpom.identity.controlplane.controller",
            "com.lightningpom.asset.controlplane.controller",
            "com.lightningpom.pipeline.controlplane.controller",
            "com.lightningpom.ai.controlplane.controller",
            "com.lightningpom.observability.controlplane.controller",
            "com.lightningpom.system.controlplane.controller",
            "com.lightningpom.audit.controlplane.controller");

    static List<Class<?>> controllers() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> found = new ArrayList<>();
        for (String basePackage : CONTROLLER_PACKAGES) {
            for (BeanDefinition candidate : scanner.findCandidateComponents(basePackage)) {
                try {
                    found.add(Class.forName(candidate.getBeanClassName()));
                } catch (ClassNotFoundException absent) {
                    throw new IllegalStateException(
                            "a scanned controller could not be loaded: " + candidate.getBeanClassName(), absent);
                }
            }
        }
        return found;
    }

    static List<String> routesOf(List<Class<?>> classes) {
        List<String> routes = new ArrayList<>();
        for (Class<?> controller : classes) {
            RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(controller, RequestMapping.class);
            List<String> bases = base == null ? List.of("") : prefixes(base.value());
            for (Method method : controller.getDeclaredMethods()) {
                collect(routes, "GET", bases, valueOf(method, GetMapping.class));
                collect(routes, "POST", bases, valueOf(method, PostMapping.class));
                collect(routes, "PUT", bases, valueOf(method, PutMapping.class));
                collect(routes, "PATCH", bases, valueOf(method, PatchMapping.class));
                collect(routes, "DELETE", bases, valueOf(method, DeleteMapping.class));
            }
        }
        return routes;
    }

    /** A bare {@code @GetMapping} carries no path and contributes only its verb to whatever the class declared. */
    private static void collect(List<String> routes, String verb, List<String> bases, List<String> paths) {
        for (String base : bases) {
            for (String path : paths) {
                routes.add(verb + " " + join(base, path));
            }
        }
    }

    /**
     * The paths one method-level mapping declares, or nothing when the method does not carry that mapping at all.
     * Read reflectively because the five shorthand annotations share no interface. A mapping with an empty
     * {@code value} is not a mapping with no route — it is the class-level path, so it contributes one empty
     * segment rather than none.
     */
    private static List<String> valueOf(Method method, Class<? extends Annotation> mapping) {
        Annotation present = AnnotatedElementUtils.findMergedAnnotation(method, mapping);
        if (present == null) {
            return List.of();
        }
        try {
            String[] declared = (String[]) mapping.getMethod("value").invoke(present);
            return declared.length == 0 ? List.of("") : List.of(declared);
        } catch (ReflectiveOperationException shape) {
            throw new IllegalStateException("a mapping annotation without a value() member: " + present, shape);
        }
    }

    private static List<String> prefixes(String[] declared) {
        return declared.length == 0 ? List.of("") : List.of(declared);
    }

    private static String join(String base, String path) {
        String head = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        String tail = path.isEmpty() || path.startsWith("/") ? path : "/" + path;
        String joined = (head + tail).replaceAll("/+", "/");
        return joined.isEmpty() ? "/" : joined;
    }
}
