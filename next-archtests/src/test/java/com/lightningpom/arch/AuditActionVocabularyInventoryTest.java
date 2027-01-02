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
package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.audit.AuditRecorder;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The audit chain's verb list, compared with the classes that actually write it.
 *
 * <p>Actions are the only thing an operator filters the chain by, and they exist as string constants spread
 * over the use cases — {@code ACTION}, {@code START_ACTION}, {@code DISABLE_ACTION}, nothing in between, no
 * enum. Earlier audits of the configuration and ops surfaces measured the same shape of gap elsewhere (a checklist
 * exists in the code and no counterpart exists in the docs, or the other way round); this is it for the
 * record. Measured on this tree: <b>four of the twenty actions were named nowhere in the docs or the handoff
 * note</b> — {@code agent.revoke}, {@code enrollment.code.create}, {@code identity.bootstrap},
 * {@code identity.membership.grant} — so a person reading a chain that contained one of them had the word
 * and not its meaning.
 *
 * <p>The scan takes actions only from classes that can write the chain (they hold an
 * {@link AuditRecorder}-typed field, directly or through a writer they delegate to), which is what keeps
 * unrelated dotted constants — a {@code java.io.tmpdir} default in a configuration class, say — from being
 * read as vocabulary. The shape rule is not decoration: MySQL compares this column with {@code utf8mb4_bin},
 * so {@code Identity.Login} would be a second verb that filters separately from {@code identity.login}.
 */
class AuditActionVocabularyInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    /** action -> the class that declares it and what a reader of the chain is being told. */
    private static final Map<String, String> VOCABULARY = new LinkedHashMap<>();

    /**
     * Verbs that were renamed but must stay seeded: historical audit rows already carry them, so the rows
     * remain part of the vocabulary even though current code no longer emits them.
     */
    private static final Set<String> LEGACY_VERBS =
            Set.of("pipeline.pause", "pipeline.resume", "pipeline.chain.dispatch");

    /** The first segment of every action; a new family is a navigability decision, not a naming whim. */
    private static final List<String> FAMILIES = List.of(
            "ai",
            "rbac",
            "platform",
            "pipeline",
            "system",
            "agent",
            "asset",
            "build",
            "command",
            "credential",
            "docker",
            "enrollment",
            "file",
            "identity",
            "mcp",
            "kb",
            "alert",
            "script",
            "service",
            "terminal");

    static {
        VOCABULARY.put(
                "ai.invoke",
                "AiService - one model completion was charged to the tenant; the detail names the model, host,"
                        + " status, character count and duration, never the prompt or the key");
        String aiAdministration =
                "AiCatalogService - AI catalog administration; details name provider/model ids and outcome only,"
                        + " never an API key, temporary test key, prompt or message body";
        VOCABULARY.put("ai.provider.create", aiAdministration);
        VOCABULARY.put("ai.provider.update", aiAdministration);
        VOCABULARY.put("ai.provider.delete", aiAdministration);
        VOCABULARY.put("ai.model.create", aiAdministration);
        VOCABULARY.put("ai.model.update", aiAdministration);
        VOCABULARY.put("ai.model.delete", aiAdministration);
        VOCABULARY.put("ai.credential.put", aiAdministration);
        VOCABULARY.put("ai.credential.delete", aiAdministration);
        VOCABULARY.put(
                "ai.provider.check",
                "AiService - one temporary provider credential was checked before a tenant saved it; the detail"
                        + " names the provider and the outcome, never the key");
        VOCABULARY.put("ai.model.preference", aiAdministration);
        VOCABULARY.put(
                "mcp.call",
                "McpToolRegistry - one read-only MCP tool was called; the actor names the client and the detail"
                        + " names the tool and duration");
        VOCABULARY.put(
                "mcp.client.create",
                "McpClientService - one MCP client was registered; the detail names the client and role, never"
                        + " the token");
        VOCABULARY.put(
                "mcp.client.revoke",
                "McpClientService - one MCP client was revoked; the detail names the client and its human name");
        VOCABULARY.put(
                "mcp.server.create",
                "McpServerService - one outbound MCP server configuration was created; the detail names the"
                        + " server, transport and never a header value");
        VOCABULARY.put(
                "mcp.server.update",
                "McpServerService - one outbound MCP server configuration was updated; the detail records the"
                        + " changed fields as booleans, never URL or header values");
        VOCABULARY.put(
                "mcp.server.delete",
                "McpServerService - one outbound MCP server configuration was deleted together with its tool"
                        + " review state; the detail names the server only");
        VOCABULARY.put(
                "mcp.server.test",
                "McpToolCatalogService - one connection test or tools/list sync ran; the detail carries the"
                        + " category and counts, never endpoint paths or header values");
        VOCABULARY.put(
                "mcp.server_tool.review",
                "McpServerService - one tool's review state was set; the detail names the tool, decision, risk"
                        + " class and the approved definition digest");
        VOCABULARY.put(
                "mcp.tool.invoke",
                "JdbcMcpToolGateway - one external tool call executed inside a chat run; the detail names the"
                        + " server, tool, status and duration, never arguments or results");
        VOCABULARY.put(
                "kb.document.create",
                "KbService - one document was ingested; the detail names the title, source type and chunk count,"
                        + " never the body");
        VOCABULARY.put("kb.document.delete", "KbService - one document and its chunks were deleted");
        VOCABULARY.put("kb.query", "KbService - one retrieval ran; the detail names the mode, hit count and duration");
        VOCABULARY.put("kb.dataset.create", "KbService - one dataset was created");
        VOCABULARY.put("kb.dataset.update", "KbService - one dataset was updated");
        VOCABULARY.put("kb.dataset.delete", "KbService - one dataset was archived");
        VOCABULARY.put("build.config.create", "CreateBuildConfigUseCase - one build configuration was recorded");
        VOCABULARY.put("build.run", "StartBuildRunUseCase - one build was handed to a runner");
        VOCABULARY.put(
                "build.release.start",
                "StartBuildReleaseUseCase - one succeeded run's artifacts were asked to ship to a managed agent;"
                        + " the detail names the configuration, run, target and path, never the bytes");
        VOCABULARY.put(
                "build.release.finish",
                "FinishBuildReleaseUseCase - that release ended, with its status, delivered counts and, on"
                        + " failure, the platform's reason [actor: the operator who asked, carried on the row]");
        VOCABULARY.put(
                "build.release.cancel",
                "CancelBuildReleaseUseCase - an operator asked a running release to stop; the detail names"
                        + " only counts, never a path or a root, and only the first cancel for one batch reaches"
                        + " the chain [actor: the operator who filed the stop]");
        VOCABULARY.put(
                "build.release.rollback",
                "RollbackBuildReleaseUseCase - an operator asked a terminal release's files to be put back;"
                        + " the detail names how many targets and captured files, never a path or a root"
                        + " [actor: the operator who filed the undo]");
        VOCABULARY.put(
                "build.hook.set",
                "ConfigureBuildHookUseCase - a webhook secret was set or rotated; the detail names the"
                        + " configuration, never the secret [actor: the operator who set the door]");
        VOCABULARY.put(
                "build.hook.clear",
                "ConfigureBuildHookUseCase - a webhook door was removed; the detail names the configuration");
        VOCABULARY.put("build.cancel", "CancelBuildRunUseCase - an operator stopped one run");
        VOCABULARY.put("pipeline.create", "ManagePipelinesUseCase - a pipeline definition was created");
        VOCABULARY.put("pipeline.update", "ManagePipelinesUseCase - a pipeline definition was edited or enabled");
        VOCABULARY.put("pipeline.delete", "ManagePipelinesUseCase - a pipeline definition was soft-deleted");
        VOCABULARY.put("pipeline.copy", "ManagePipelinesUseCase - a pipeline definition was copied");
        VOCABULARY.put(
                "pipeline.validate",
                "ManagePipelinesUseCase - a declarative pipeline definition was checked without being saved");
        VOCABULARY.put(
                "pipeline.graph.upgrade",
                "ManagePipelinesUseCase - an explicit v1-to-v2 definition draft was produced without persistence");
        VOCABULARY.put(
                "pipeline.revision.restore",
                "ManagePipelinesUseCase - an immutable definition revision was restored as a new version");
        VOCABULARY.put(
                "pipeline.import",
                "ManagePipelinesUseCase - a portable JSON or YAML definition was imported as a disabled draft");
        VOCABULARY.put(
                "pipeline.export",
                "ManagePipelinesUseCase - a portable definition view was exported without plaintext secrets");
        VOCABULARY.put(
                "pipeline.simulate",
                "SimulatePipelineUseCase - a side-effect-free graph prediction was stored for twenty-four hours");
        VOCABULARY.put("pipeline.run", "RunPipelineUseCase - a pipeline run was queued");
        VOCABULARY.put("pipeline.cancel", "RunPipelineUseCase - a pipeline cancellation was requested");
        VOCABULARY.put("pipeline.rerun", "RunPipelineUseCase - a terminal pipeline run was queued again");
        VOCABULARY.put("pipeline.pause", "RunPipelineUseCase - legacy phase-two pause verb retained for history");
        VOCABULARY.put("pipeline.resume", "RunPipelineUseCase - legacy phase-two resume verb retained for history");
        VOCABULARY.put(
                "pipeline.run.pause",
                "RunPipelineUseCase - an operator manually paused a running pipeline (V139 spec name)");
        VOCABULARY.put(
                "pipeline.run.resume",
                "RunPipelineUseCase - an operator resumed a manually paused pipeline (V139 spec name)");
        VOCABULARY.put(
                "pipeline.run.retry.stage",
                "RetryPipelineStageUseCase - a terminal aggregate stage or matrix instance and its descendants were reset");
        VOCABULARY.put("pipeline.approve", "DecidePipelineApprovalUseCase - a pending approval was decided");
        VOCABULARY.put("pipeline.chain.create", "ManagePipelineChainsUseCase - a same-tenant chain edge was created");
        VOCABULARY.put("pipeline.chain.update", "ManagePipelineChainsUseCase - a chain edge was edited or enabled");
        VOCABULARY.put("pipeline.chain.delete", "ManagePipelineChainsUseCase - a chain edge was soft-deleted");
        VOCABULARY.put(
                "pipeline.chain.dispatch",
                "PipelineChainReconciler - legacy phase-three dispatch verb retained for history");
        VOCABULARY.put(
                "pipeline.chain.fire",
                "PipelineChainReconciler - a chain event started one downstream run (V139 spec name)");
        VOCABULARY.put("pipeline.chain.skip", "PipelineChainReconciler - a chain event was skipped with a reason");
        VOCABULARY.put("pipeline.chain.fail", "PipelineChainReconciler - a chain event exhausted its dispatch retries");
        VOCABULARY.put(
                "pipeline.grant.create",
                "ManagePipelineGrantsUseCase - a cross-tenant grant application or authorization was filed");
        VOCABULARY.put(
                "pipeline.grant.approve",
                "ManagePipelineGrantsUseCase - the counterparty approved a grant and both mirrors now exist");
        VOCABULARY.put(
                "pipeline.grant.revoke",
                "ManagePipelineGrantsUseCase - a grant was revoked and both sides stopped future triggers");
        VOCABULARY.put(
                "pipeline.grant.read",
                "ViewPipelineUseCase - a counterparty read a granted run status, output, log or artifact");
        VOCABULARY.put(
                "pipeline.grant.expire",
                "PipelineChainReconciler - a granted chain was refused because the authorization expired");
        VOCABULARY.put(
                "pipeline.template.share",
                "ManagePipelineTemplateSharesUseCase - a template was offered to another tenant or previewed");
        VOCABULARY.put(
                "pipeline.template.approve",
                "ManagePipelineTemplateSharesUseCase - the receiving tenant approved a shared template");
        VOCABULARY.put(
                "pipeline.template.revoke",
                "ManagePipelineTemplateSharesUseCase - either side stopped future instantiations");
        VOCABULARY.put(
                "pipeline.queue.admit",
                "ManagePipelineQuotaUseCase - a waiting run or stage was admitted manually or by the executor");
        VOCABULARY.put(
                "pipeline.queue.expire",
                "ManagePipelineQuotaUseCase - a waiting run or stage expired before admission");
        VOCABULARY.put(
                "pipeline.queue.cancel",
                "ManagePipelineQuotaUseCase - a queued run or stage was cancelled after its subject reached a terminal state");
        VOCABULARY.put(
                "pipeline.quota.update",
                "ManagePipelineQuotaUseCase - a platform administrator changed a tenant, definition or global quota");
        VOCABULARY.put(
                "pipeline.trigger.create", "ManagePipelineTriggersUseCase - a cron or webhook trigger was created");
        VOCABULARY.put(
                "pipeline.trigger.update", "ManagePipelineTriggersUseCase - a trigger or its secret was updated");
        VOCABULARY.put("pipeline.trigger.delete", "ManagePipelineTriggersUseCase - a trigger was removed");
        VOCABULARY.put(
                "pipeline.trigger.missed",
                "PipelineCronScheduler - a due occurrence was skipped once instead of being replayed");
        VOCABULARY.put("pipeline.template.create", "ManagePipelineTemplatesUseCase - a tenant template was created");
        VOCABULARY.put("pipeline.template.update", "ManagePipelineTemplatesUseCase - a tenant template was edited");
        VOCABULARY.put(
                "pipeline.template.delete", "ManagePipelineTemplatesUseCase - a tenant template was soft-deleted");
        VOCABULARY.put(
                "pipeline.template.instantiate",
                "ManagePipelinesUseCase - a new pipeline definition was created from a tenant template");
        VOCABULARY.put(
                "pipeline.agent.unreported",
                "PipelineReconciler - an authenticated agent missed two consecutive stage-activity heartbeat reports");
        VOCABULARY.put("build.config.update", "UpdateBuildConfigUseCase - one build configuration was edited");
        VOCABULARY.put("build.config.delete", "DeleteBuildConfigUseCase - one build configuration was forgotten");
        VOCABULARY.put(
                "build.runner.register",
                "RegisterRunnerUseCase - a spent enrollment code became one" + " build-domain roster row");
        VOCABULARY.put("build.repository.create", "CreateGitRepositoryUseCase - a repository credential was recorded");
        VOCABULARY.put("build.repository.delete", "DeleteGitRepositoryUseCase - a repository credential was forgotten");
        VOCABULARY.put("agent.register", "RegisterAgentUseCase - a spent enrollment code became one roster row");
        VOCABULARY.put("agent.revoke", "RevokeAgentUseCase - a roster row was retired");
        VOCABULARY.put("asset.create", "CreateAssetUseCase - an SSH host was recorded for this tenant");
        VOCABULARY.put("asset.update", "UpdateAssetUseCase - its readable fields were edited");
        VOCABULARY.put("asset.credential.rotate", "UpdateAssetUseCase - its stored credential was replaced");
        VOCABULARY.put("asset.delete", "DeleteAssetUseCase - the host and its stored credential were removed");
        VOCABULARY.put("asset.host_key.pin", "ProbeAssetUseCase - the first successful probe pinned the host key");
        VOCABULARY.put(
                "asset.host_key.reset",
                "ResetAssetHostKeyUseCase - an operator cleared the pin after"
                        + " checking the new fingerprint out of band");
        VOCABULARY.put("command.dispatch", "DispatchCommandUseCase - a command was sent to a machine");
        VOCABULARY.put(
                "command.rejected",
                "DispatchCommandUseCase - the deployment's optional deny policy refused a literal argv"
                        + " before it reached the machine; the event carries the matched token as its reason");
        VOCABULARY.put(
                "command.abort",
                "AbortCommandUseCase - somebody entitled asked a running command to"
                        + " stop and the instruction reached the machine; the command's own result, with a null exit"
                        + " code, is written by the thread that dispatched it");
        VOCABULARY.put(
                "docker.container.start",
                "ChangeContainerStateUseCase - an operator started a container; the detail names the container,"
                        + " and the row is written only after the engine accepted the request");
        VOCABULARY.put(
                "docker.container.stop",
                "ChangeContainerStateUseCase - an operator stopped a container; the detail names the container");
        VOCABULARY.put(
                "docker.container.restart",
                "ChangeContainerStateUseCase - an operator restarted a container; the detail names the container");
        VOCABULARY.put(
                "docker.container.pause",
                "ChangeContainerStateUseCase - an operator paused a container; the detail names the container");
        VOCABULARY.put(
                "docker.container.unpause",
                "ChangeContainerStateUseCase - an operator resumed a paused container; the detail names the container");
        VOCABULARY.put(
                "docker.container.remove",
                "ChangeContainerStateUseCase - an operator removed a container; the detail names the container"
                        + " and whether force was used");
        VOCABULARY.put(
                "docker.exec",
                "OpenDockerExecUseCase - an operator opened an interactive process inside a container; the detail"
                        + " names the container, the user the process runs as and a bounded argv summary, never the"
                        + " stdin or the output");
        VOCABULARY.put(
                "docker.image.pull",
                "PullImageUseCase - an image pull finished; the detail names the reference, the registry when one"
                        + " was used, the outcome, the reason class of a failure and the milliseconds it took");
        VOCABULARY.put(
                "docker.image.remove",
                "RemoveImageUseCase - an operator deleted an image; the detail names the reference and whether"
                        + " force was used");
        VOCABULARY.put(
                "docker.swarm.service.remove",
                "ChangeSwarmServiceUseCase - an operator removed one service from a manager's cluster; the detail"
                        + " names the service, never the confirmation echo the agent checked before removing");
        VOCABULARY.put(
                "docker.swarm.service.image_update",
                "ChangeSwarmServiceUseCase - an operator replaced the image one Swarm service runs; the detail"
                        + " names the service, the new image and the engine version it was chosen against");
        VOCABULARY.put(
                "docker.swarm.service.create",
                "UpsertSwarmServiceUseCase - an operator created a whole service from its full spec; the detail"
                        + " names the service and its name, never the env, command or volume content");
        VOCABULARY.put(
                "docker.swarm.service.update",
                "UpsertSwarmServiceUseCase - an operator rewrote a whole service at the engine version it was"
                        + " read at; the detail names the service and its name, never the spec's content");
        VOCABULARY.put(
                "docker.swarm.init",
                "ChangeSwarmClusterUseCase - an owner turned a machine into the first manager of a new cluster;"
                        + " the detail carries only the explicit force flag");
        VOCABULARY.put(
                "docker.swarm.join",
                "ChangeSwarmClusterUseCase - an owner joined a machine to an existing cluster; the detail carries"
                        + " the manager-address count, never the join token");
        VOCABULARY.put(
                "docker.swarm.leave",
                "ChangeSwarmClusterUseCase - an owner made a machine leave its cluster after echoing the swarm"
                        + " id; the detail carries the explicit force flag");
        VOCABULARY.put(
                "docker.swarm.node.remove",
                "ChangeSwarmClusterUseCase - an owner removed one node after echoing its id; the detail names the"
                        + " node");
        VOCABULARY.put(
                "docker.swarm.node.update",
                "ChangeSwarmClusterUseCase - an owner changed one node's availability or role; the detail names"
                        + " the node and the fields that changed");
        VOCABULARY.put(
                "docker.registry.create",
                "CreateDockerRegistryUseCase - an owner recorded a private registry; the detail names the host"
                        + " and the username, never the secret");
        VOCABULARY.put(
                "docker.registry.delete",
                "DeleteDockerRegistryUseCase - an owner forgot a registry; the detail names the host");
        VOCABULARY.put(
                "enrollment.code.create",
                "CreateEnrollmentCodeUseCase - a code was minted for a machine" + " to present once");
        VOCABULARY.put(
                "file.download",
                "ReadAssetFileUseCase - a text file on an SSH asset was opened, or a"
                        + " file was downloaded; the detail names the path and the bytes, never the content");
        VOCABULARY.put(
                "file.chmod",
                "WriteAssetFileUseCase - one entry's permission bits were replaced; the detail names the path and the"
                        + " mode, and setuid/setgid/sticky are outside the accepted range");
        VOCABULARY.put(
                "file.extract",
                "WriteAssetFileUseCase - an uploaded zip/tar.gz archive was expanded into"
                        + " an existing directory; the detail names the archive, file count and bytes, and a partial"
                        + " upload says how many files had already landed");
        VOCABULARY.put(
                "file.compress",
                "WriteAssetFileUseCase - selected entries were packed into one zip"
                        + " beside them; the detail names the archive, bytes and digest, never the content");
        VOCABULARY.put(
                "file.write",
                "WriteAssetFileUseCase - a text body was replaced under the digest the"
                        + " editor read; a mismatch is refused rather than overwritten");
        VOCABULARY.put(
                "agent.upgrade.precheck",
                "AgentUpgradePrecheckUseCase - a signed package was checked before any byte moved");
        VOCABULARY.put(
                "agent.upgrade.start",
                "AgentUpgradeStartUseCase - a prechecked upgrade was driven through offer/push/apply");
        VOCABULARY.put(
                "agent.upgrade.observe", "AgentUpgradeObserver - an agent's phase report was folded into the ledger");
        VOCABULARY.put("agent.file.write", "WriteAgentFileUseCase - a text file on a managed machine was replaced");
        VOCABULARY.put("agent.file.rename", "WriteAgentFileUseCase - one entry on a managed machine was renamed");
        VOCABULARY.put("agent.file.delete", "WriteAgentFileUseCase - one file on a managed machine was removed");
        VOCABULARY.put("agent.file.chmod", "WriteAgentFileUseCase - one entry on a managed machine changed mode");
        VOCABULARY.put(
                "file.upload",
                "WriteAssetFileUseCase - a file was copied onto the host, with whether"
                        + " the caller asked to replace an existing one");
        VOCABULARY.put("file.mkdir", "WriteAssetFileUseCase - one directory was created under an existing parent");
        VOCABULARY.put("file.rename", "WriteAssetFileUseCase - an entry was renamed inside its own directory");
        VOCABULARY.put(
                "file.delete",
                "WriteAssetFileUseCase - an entry was removed; a directory only when the"
                        + " caller said recursive, and links are unlinked rather than followed");
        VOCABULARY.put(
                "file.capture",
                "BuildReleaseRunner - the target's current copy of a file was pulled to the control plane"
                        + " before the release overwrote it; the detail names the path and its bytes, never the"
                        + " content [actor: the operator who asked for the release]");
        VOCABULARY.put("file.push.start", "PushFileUseCase - a transfer was opened toward a customer machine");
        VOCABULARY.put("file.push.finish", "PushFileUseCase - that transfer ended, with the outcome and bytes");
        VOCABULARY.put(
                "file.push.reconcile",
                "TransferReconciler - the agent reported the push published and the heartbeat closed a row whose"
                        + " driver died before writing its terminal [actor: agent/<id>]");
        VOCABULARY.put("file.pull.start", "PullFileUseCase - a transfer was opened away from a customer machine");
        VOCABULARY.put("file.pull.finish", "PullFileUseCase - that transfer ended");
        VOCABULARY.put(
                "file.pull.reconcile",
                "PullSpoolReconciler - a pull entry found the instance's own"
                        + " spool holding a verified download or an expired half-file and closed a row whose driver"
                        + " died before writing its terminal [actor: spool]");
        VOCABULARY.put(
                "file.transfer.cancel",
                "CancelTransferUseCase - somebody entitled asked a transfer to" + " stop and forget its bytes");
        VOCABULARY.put(
                "identity.bootstrap",
                "BootstrapAdminAccount - the first operator account was created"
                        + " because the deployment named one to mint [target: user/<login name>]");
        VOCABULARY.put("identity.login", "RecordOperatorLoginUseCase - an operator signed in");
        VOCABULARY.put(
                "identity.membership.grant", "GrantMembershipUseCase - a person gained a role in this" + " tenant");
        VOCABULARY.put(
                "identity.membership.revoke", "RevokeMembershipUseCase - a person lost roles in this" + " tenant");
        VOCABULARY.put("identity.password.change", "ChangePasswordUseCase - a person replaced their own" + " password");
        VOCABULARY.put(
                "identity.password.reset",
                "ResetMemberPasswordUseCase - an administrator set a"
                        + " password for somebody else, who now owes a change");
        VOCABULARY.put(
                "identity.session.evict",
                "EvictOperatorSessionUseCase - somebody entitled ended one signed-in"
                        + " session in this tenant; the person has to sign in again");
        VOCABULARY.put(
                "identity.mfa.enroll",
                "ConfirmMfaEnrollmentUseCase - a person proved a code from the"
                        + " authenticator they just enrolled; the factor is now required for their next sign-ins");
        VOCABULARY.put(
                "identity.mfa.disable",
                "DisableMfaUseCase - a person removed an enrolled factor after proving a current"
                        + " code; deployments that enforce role-based enrollment keep this route closed"
                        + " to privileged roles");
        VOCABULARY.put(
                "identity.mfa.reset",
                "ResetMemberMfaUseCase - an OWNER cleared somebody else's"
                        + " registration after a lost device; every session of that person ends");
        VOCABULARY.put(
                "identity.oidc.bind",
                "BindOidcIdentityUseCase - a verified external subject was bound to an existing local account; the"
                        + " detail names the issuer and subject, and the binding is never moved afterwards. The automatic"
                        + " sign-in route (ResolveOidcLoginUseCase) only binds non-privileged accounts; a privileged one"
                        + " is bound from its own session and says via=explicit");
        VOCABULARY.put(
                "identity.oidc.unbind",
                "BindOidcIdentityUseCase - an OWNER removed the external identity an"
                        + " account signed in with; the detail names the issuer and how many sessions ended, and the"
                        + " local credential is untouched");
        VOCABULARY.put(
                "identity.invitation.create",
                "CreateInvitationUseCase - an OWNER minted a one-shot invitation for"
                        + " a new account in this tenant; the secret is not in the detail, and the event names the"
                        + " login name and roles it will create [target: user/<login name>]");
        VOCABULARY.put(
                "identity.invitation.accept",
                "AcceptInvitationUseCase - the invited person spent the secret and"
                        + " the account plus its membership were written; the actor is the new account itself");
        VOCABULARY.put(
                "identity.invitation.revoke",
                "RevokeInvitationUseCase - an OWNER took back a pending invitation"
                        + " before anybody accepted it [target: user/<login name>]");
        VOCABULARY.put("identity.tenant.create", "CreateTenantUseCase - a tenant was brought into existence");
        VOCABULARY.put(
                "identity.tenant.select",
                "SelectTenantUseCase - a person moved their session into a" + " tenant they belong to");
        VOCABULARY.put(
                "identity.user.create", "CreateUserUseCase - an account was created [target: user/<login" + " name>]");
        VOCABULARY.put("identity.user.disable", "SetAccountStatusUseCase - an account can no longer sign in");
        VOCABULARY.put("identity.user.enable", "SetAccountStatusUseCase - it can again");
        VOCABULARY.put(
                "terminal.open",
                "TerminalWebSocketHandler - a terminal session reached the asset and"
                        + " the shell was ready; no keystrokes are recorded");
        VOCABULARY.put("rbac.role.create", "ManageRolesUseCase - a tenant role was created");
        VOCABULARY.put(
                "rbac.role.update", "ManageRolesUseCase - a tenant role's actions, menus or scopes were replaced");
        VOCABULARY.put("rbac.role.delete", "ManageRolesUseCase - a tenant role was deleted");
        VOCABULARY.put("rbac.member.roles", "ManageRolesUseCase - one member's role set was replaced");
        VOCABULARY.put("platform.admin.grant", "ManagePlatformAdminsUseCase - a platform administrator was granted");
        VOCABULARY.put("platform.admin.revoke", "ManagePlatformAdminsUseCase - a platform administrator was revoked");
        VOCABULARY.put("platform.tenant.status", "SetTenantStatusUseCase - a tenant was suspended or restored");
        VOCABULARY.put(
                "credential.rotate",
                "RotateCredentialKeysUseCase - every stored credential was re-sealed to the active key version");
        VOCABULARY.put("script.create", "CreateScriptUseCase - a script body entered the tenant library");
        VOCABULARY.put(
                "service.create",
                "CreateServiceUseCase - one constant service was recorded; the detail names the machine, the"
                        + " run mode and the definition version, never the environment values");
        VOCABULARY.put(
                "service.update",
                "UpdateServiceUseCase - that definition was replaced under a moved version; the same non-secret"
                        + " detail");
        VOCABULARY.put(
                "service.delete",
                "DeleteServiceUseCase - the definition and its runtime mirror left the tenant after the caller"
                        + " echoed the service name");
        VOCABULARY.put(
                "service.start",
                "StartServiceUseCase - a live machine accepted the start; a manual start also clears the agent's"
                        + " crash window, which is how a FAILED service comes back");
        VOCABULARY.put("service.stop", "StopServiceUseCase - a live machine accepted the stop and any pending restart");
        VOCABULARY.put(
                "service.restart",
                "RestartServiceUseCase - a live machine stopped and relaunched the process after the operator"
                        + " asked");
        VOCABULARY.put(
                "service.logs.clear",
                "ClearServiceLogsUseCase - a service's output files were wiped after the caller echoed its name;"
                        + " the detail names the file count, never the output");
        VOCABULARY.put(
                "script.update", "UpdateScriptUseCase - a script body was replaced under an optimistic snapshot");
        VOCABULARY.put(
                "script.delete", "DeleteScriptUseCase - a script left the library; the chain keeps the deletion");
        VOCABULARY.put(
                "script.run",
                "RunScriptUseCase - one stored script was expanded and dispatched to a"
                        + " machine; the row records the script, the command and the outcome, never the rendered body");
        VOCABULARY.put(
                "identity.tenant.variable.set",
                "SetTenantVariableUseCase - one tenant-wide variable was written or replaced; the detail names the"
                        + " variable and whether it is sealed, never the value");
        VOCABULARY.put(
                "identity.tenant.variable.delete",
                "DeleteTenantVariableUseCase - one tenant-wide variable left the set; the detail says whether this"
                        + " call removed a row");
        VOCABULARY.put(
                "script.trigger",
                "RunScriptTriggerUseCase - a public trigger started one stored script; the actor is"
                        + " script-trigger:<id>, and the detail names the script, the trigger, the machine and the run,"
                        + " never the token or a variable value");
        VOCABULARY.put(
                "terminal.close", "TerminalWebSocketHandler - that session ended, with its duration and" + " outcome");
        VOCABULARY.put(
                "alert.channel.create",
                "CreateAlertChannelUseCase - one notification channel was recorded; the detail names the channel,"
                        + " its kind and its host, never the sealed config");
        VOCABULARY.put(
                "alert.channel.update",
                "UpdateAlertChannelUseCase - that channel was replaced, with the same non-secret detail");
        VOCABULARY.put(
                "alert.channel.delete",
                "DeleteAlertChannelUseCase - that channel left the tenant; the chain keeps the deletion");
        VOCABULARY.put(
                "alert.channel.test",
                "TestAlertChannelUseCase - one fixed test message was sent (or refused), with the result but"
                        + " no secret and no recipient data");
        VOCABULARY.put(
                "alert.rule.create",
                "CreateAlertRuleUseCase - one rule was recorded with its owners and channels; the detail names"
                        + " the rule and its type, never the parameters");
        VOCABULARY.put(
                "alert.rule.update",
                "UpdateAlertRuleUseCase - that rule was replaced, with the same non-secret detail");
        VOCABULARY.put(
                "alert.rule.delete",
                "DeleteAlertRuleUseCase - that rule left the tenant; the chain keeps the deletion");
        VOCABULARY.put(
                "alert.rule.silence",
                "SilenceAlertRuleUseCase - a rule's silence was set or cleared, with the result but no recipient"
                        + " or channel data");
        VOCABULARY.put(
                "alert.monitor.create",
                "ManageMonitorItemsUseCase - one monitor item was created; the detail names the item name, kind"
                        + " and created outcome");
        VOCABULARY.put(
                "alert.monitor.update",
                "ManageMonitorItemsUseCase - one monitor item was edited or enabled/disabled; the detail names"
                        + " the item name, kind, enabled flag and updated outcome");
        VOCABULARY.put(
                "alert.monitor.delete",
                "ManageMonitorItemsUseCase - one monitor item was deleted; the detail names the item name, kind"
                        + " and deleted outcome");
        VOCABULARY.put(
                "alert.delivery.resend",
                "ResendAlertDeliveryUseCase - one dead or failed delivery was put back in the pending queue; the"
                        + " detail names the result, never the channel secret");
        VOCABULARY.put(
                "system.backup.create",
                "SystemBackupService - one platform backup archive was written; the detail names its size and"
                        + " the first twelve hex characters of its digest, never the key");
        VOCABULARY.put(
                "system.backup.delete", "SystemBackupService - one platform backup archive and its row were removed");
        VOCABULARY.put(
                "command.batch.dispatch",
                "CommandBatchService - one script template was fanned out to a bounded target list; each target"
                        + " still writes its own command.dispatch");
        VOCABULARY.put(
                "command.batch.cancel",
                "CommandBatchService - an operator stopped a batch; undispatched targets read as CANCELLED"
                        + " and running ones go through the existing command.abort");
        VOCABULARY.put(
                "system.certificate.create",
                "SystemCertificateService - one X.509 certificate and its private key were sealed into the platform"
                        + " inventory; the detail names the fingerprint prefix, never the key");
        VOCABULARY.put(
                "system.ip_geo.import",
                "IpGeoService - an administrator replaced the platform IP geo dataset by uploading a CSV text;"
                        + " the detail names the row count, byte size and file name, never the contents");
        VOCABULARY.put(
                "system.ip_geo.refresh",
                "IpGeoService - the platform IP geo dataset was replaced from the configured update URL (by an"
                        + " administrator or the scheduler); the detail names the row count and byte size");
        VOCABULARY.put("system.certificate.delete", "SystemCertificateService - one certificate row was removed");
        VOCABULARY.put(
                "system.config.update",
                "SystemSettingsService - one or more typed platform settings were written; the detail names"
                        + " how many, never the values");
        VOCABULARY.put(
                "system.backup.restore",
                "SystemBackupService - one backup was decrypted and staged; applying it is an operator step, so"
                        + " the detail names the staging directory and the result");
    }

    private static final Pattern ACTION_SHAPE = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+");

    /**
     * The verbs this table accounts for. Until V43 {@link BoundedColumnInventoryTest} compared the schema's
     * CHECK list against exactly this set; since V43 the seed-row test below does, against the rows the
     * migrations insert into audit_action. The two copies of the vocabulary - Java constants and DDL - still
     * move together, and that is why this table is not private to its own test any more.
     */
    static Set<String> actions() {
        return VOCABULARY.keySet();
    }

    @Test
    void everyActionWrittenByAClassThatCanAppendToTheChainIsOnThisTable() {
        Map<String, List<String>> found = writtenActions();
        List<String> unlisted = new ArrayList<>();
        found.forEach((action, owners) -> {
            if (!VOCABULARY.containsKey(action)) {
                unlisted.add(action + " declared by " + owners);
            }
        });
        assertTrue(
                unlisted.isEmpty(),
                "these audit actions are written by the code but named by nobody's list:"
                        + " " + unlisted
                        + "\n"
                        + "the chain is what an operator filters, and a verb they cannot look up is a thing the"
                        + " platform does without telling anyone; add the row here and the meaning in the docs in the"
                        + " same change");
    }

    @Test
    void everyRowOnThisTableIsStillWrittenByTheClassItNames() {
        Map<String, List<String>> found = writtenActions();
        List<String> stale = new ArrayList<>();
        for (Map.Entry<String, String> row : VOCABULARY.entrySet()) {
            if (LEGACY_VERBS.contains(row.getKey())) {
                continue;
            }
            List<String> owners = found.get(row.getKey());
            String expected = row.getValue().split(" - ", 2)[0];
            if (owners == null) {
                stale.add(row.getKey() + " is on the table but no class writes it any more (the table claims a"
                        + " verb the product stopped recording)");
            } else if (owners.stream().noneMatch(owner -> owner.equals(expected))) {
                stale.add(row.getKey() + " is declared by " + owners + ", not by " + expected + " as this row says");
            }
        }
        assertTrue(stale.isEmpty(), "these rows of the vocabulary no longer describe the tree: " + stale);
    }

    @Test
    void everyActionIsNavigableAndFitsTheColumn() {
        Map<String, List<String>> found = writtenActions();
        List<String> wrong = new ArrayList<>();
        for (String action : found.keySet()) {
            if (!ACTION_SHAPE.matcher(action).matches()) {
                wrong.add(action + " is not lowercase-dotted-dotted");
            } else if (!FAMILIES.contains(action.substring(0, action.indexOf('.')))) {
                wrong.add(action + " starts a new family (families so far: " + FAMILIES + ")");
            } else if (action.length() > declaredActionWidth("mysql")
                    || action.length() > declaredActionWidth("sqlite")) {
                wrong.add(action + " is " + action.length() + " characters, longer than the action column"
                        + " declares in one of the dialects");
            }
        }
        assertTrue(
                wrong.isEmpty(),
                "the chain is compared case-sensitively on MySQL (utf8mb4_bin) and"
                        + " filtered by prefix by whoever reads it, so these verbs are shaped wrong: " + wrong);
    }

    /** Two classes writing the same verb means a reader cannot tell who did it from the action alone. */
    @Test
    void noActionIsDeclaredByTwoDifferentClasses() {
        List<String> shared = new ArrayList<>();
        writtenActions().forEach((action, owners) -> {
            if (owners.size() > 1) {
                shared.add(action + " <- " + owners);
            }
        });
        assertTrue(
                shared.isEmpty(),
                "these verbs are written by more than one class, so the action alone stops"
                        + " identifying who recorded it: " + shared);
    }

    /**
     * The own-trail read binds lifecycle rows to the login-name id space through
     * {@code LOGIN_NAME_TARGET_ACTIONS} - a hardcoded pair whose failure mode is silence (a new action that
     * writes login-name targets stays unreadable forever). The two rows above carry a target-space mark, and
     * this test demands the marked set equal the set the read names, so the pair and the table can only move
     * together.
     */
    @Test
    void theOwnTrailBindingNamesExactlyTheActionsMarkedAsSpellingLoginNameTargets() throws IOException {
        TreeSet<String> namedByTheRead = ownTrailBindingActions();
        TreeSet<String> markedAsLoginName = new TreeSet<>();
        VOCABULARY.forEach((action, row) -> {
            if (row.contains("[target: user/<login name>]")) {
                markedAsLoginName.add(action);
            }
        });
        assertTrue(
                markedAsLoginName.equals(namedByTheRead),
                "the vocabulary marks " + markedAsLoginName
                        + " as spelling their target in the login-name space, but the own-trail read names "
                        + namedByTheRead + " - a new login-name-target action was added to one side and not the other,"
                        + " and its rows would be silently unreadable on the own trail");
    }

    /** The actions the own-trail read's binding names, parsed from its source and resolved off the vocabulary. */
    private static TreeSet<String> ownTrailBindingActions() throws IOException {
        String source = sourceOf(
                "next-identity-access/src/main/java/com/lightningpom/identity/core/usecase",
                "ReadOwnAccountTrailUseCase.java");
        Matcher initializer = Pattern.compile("LOGIN_NAME_TARGET_ACTIONS\\s*=\\s*Set\\.of\\(([^)]*)\\)")
                .matcher(source);
        assertTrue(
                initializer.find(),
                "no LOGIN_NAME_TARGET_ACTIONS Set.of(...) in the read's source - the"
                        + " instrument is broken, not the binding");
        TreeSet<String> named = new TreeSet<>();
        for (String arg : initializer.group(1).split(",")) {
            String constant = arg.trim();
            String declaringClass = constant.substring(0, constant.indexOf('.'));
            List<String> actions = new ArrayList<>();
            VOCABULARY.forEach((action, row) -> {
                if (row.startsWith(declaringClass + " - ")) {
                    actions.add(action);
                }
            });
            assertTrue(
                    actions.size() == 1,
                    declaringClass + " maps to " + actions + " on the vocabulary - the"
                            + " binding's constant cannot be resolved to exactly one action");
            named.add(actions.getFirst());
        }
        return named;
    }

    /**
     * {@code F3} of the fourth follow-up review: the pair-and-table assertion above cannot see a use case that
     * <em>starts</em> writing login-name targets without joining either side - its rows would be silently
     * unreadable on the own trail forever, and every machine stays green. This scan walks the production
     * sources for {@code AuditTargets.USER +} expressions and demands that the ones spelling a login-name-shaped
     * expression belong to a class whose action the binding names. The floor keeps "the scan matched nothing"
     * from reading as "the tree is clean", and is pinned to the nine the tree writes today so a site can simply
     * go missing without this saying so.
     *
     * <p>Three limits of this instrument, said here rather than left to be discovered:
     *
     * <ul>
     *   <li>the shape is read from the <em>spelling</em> of the expression, not its type - a login name carried
     *       in a variable nobody would name {@code login} is not seen by this scan. A type-level reading needs
     *       the {@code JavaClasses} model this class already imports, and that is the way to widen it.</li>
     *   <li>attribution is per class: one login-shaped write in a class that declares several actions demands
     *       every one of them in the binding. That direction is over-red, never over-green - it is stated so
     *       the next person loosens the scan's shape test and not the rule.</li>
     *   <li>a writer that builds the target string but holds no {@link AuditRecorder}-typed field never reaches
     *       {@link #writtenActions()}, so its class maps to no action and this scan has nothing to name. The
     *       same reading runs the other way for the own-trail read itself, which composes a login-name address
     *       without writing one: it appears in the scan's class list, maps to no action, and drops out - the
     *       scan counts target composition, not chain writes.</li>
     * </ul>
     */
    @Test
    void everyLoginNameShapedTargetExpressionIsDeclaredInTheOwnTrailBinding() throws IOException {
        TreeSet<String> namedByTheRead = ownTrailBindingActions();
        Map<String, List<String>> matches = new TreeMap<>();
        int scanned = 0;
        // The adapters bundle is the third production source root that writes audit targets; without it a
        // login-shaped target composed there would be invisible to the own-trail binding check below.
        for (Path file : MainSources.javaFiles()) {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            // The value may sit on the next line, which is how this file writes its own long appends:
            // a single-line pattern would let such a writer out of the count and out of the rule.
            Matcher expression =
                    Pattern.compile("AuditTargets\\.USER\\s*\\+\\s*([^\\n;]*)").matcher(text);
            while (expression.find()) {
                scanned++;
                if (!expression.group(1).toLowerCase().contains("login")) {
                    continue;
                }
                String className = file.getFileName().toString().replace(".java", "");
                matches.computeIfAbsent(className, _ -> new ArrayList<>())
                        .add(expression.group(1).trim());
            }
        }
        System.out.println("[targets] scanned=" + scanned + " loginShaped=" + matches.keySet() + " namedByTheRead="
                + namedByTheRead);
        assertTrue(
                scanned >= 9,
                "the scan matched " + scanned + " AuditTargets.USER expressions, below the"
                        + " nine the tree writes today - the instrument is broken, not the tree");
        Map<String, List<String>> actionByClass = new TreeMap<>();
        writtenActions()
                .forEach((action, owners) -> owners.forEach(owner -> actionByClass
                        .computeIfAbsent(owner, _ -> new ArrayList<>())
                        .add(action)));
        List<String> undeclared = new ArrayList<>();
        matches.forEach((className, windows) -> {
            for (String action : actionByClass.getOrDefault(className, List.of())) {
                if (!namedByTheRead.contains(action)) {
                    undeclared.add(className + " writes " + action + " with a login-name-shaped expression ("
                            + windows.getFirst() + ") that the own-trail binding does not name");
                }
            }
        });
        assertTrue(
                undeclared.isEmpty(),
                "these login-name-shaped target writers are missing from the own-trail"
                        + " binding, so their rows would be silently unreadable on the own trail: " + undeclared);
    }

    @Test
    void theScanReadsTheVocabulary() {
        Map<String, List<String>> found = writtenActions();
        TreeSet<String> families = new TreeSet<>();
        found.keySet().forEach(a -> families.add(a.substring(0, a.indexOf('.'))));
        System.out.println("[audit] actions=" + found.size() + " classes="
                + chainWriters().size()
                + " families=" + families + " columnWidth=" + declaredActionWidth("mysql") + "/"
                + declaredActionWidth("sqlite"));
        assertTrue(
                found.size() >= 20,
                "the scan read " + found.size() + " actions, below the 20 the tree"
                        + " writes today - the instrument is broken, not the vocabulary");
        assertTrue(
                chainWriters().size() >= 12,
                "the scan found " + chainWriters().size()
                        + " classes that can append to the chain, below the 12 it was built against");
        assertTrue(
                families.containsAll(FAMILIES),
                "the scan saw families " + families + " but expects " + FAMILIES
                        + "; a whole family missing means the scan is not reaching those packages");
    }

    /**
     * The vocabulary became a schema fact when it was written into a CHECK list; V43 moved it to the
     * {@code audit_action} reference table so a new verb costs one INSERT instead of a rebuild of the chain
     * table. The list is still a second copy of the constants the chain-writing classes declare, so where that
     * copy lives is where it is compared now: the seed rows every migration inserts, read in version order.
     * Both directions are the old CHECK comparison's: a constant with no row and a row no constant produces
     * both redden here.
     */
    @Test
    void theReferenceTableIsSeededWithExactlyTheActionsTheWritersDeclare() throws IOException {
        Set<String> mysql = seededActions("mysql");
        Set<String> sqlite = seededActions("sqlite");
        assertEquals(
                new TreeSet<>(VOCABULARY.keySet()),
                mysql,
                "the mysql migrations seed " + mysql.size()
                        + " verbs while this table declares " + VOCABULARY.size()
                        + " - the chain refuses a verb the reference table does not hold, so a constant with no row is"
                        + " a runtime failure and a row no constant writes is a verb nobody can look up");
        assertEquals(
                mysql,
                sqlite,
                "the two dialects seed different vocabularies, so the engines refuse"
                        + " different verbs - the two copies have to move together");
        for (String dialect : List.of("mysql", "sqlite")) {
            String introduced = resource(
                    "db/migration/" + dialect + "/" + migrations(dialect).get(introductionVersion(dialect)));
            Matcher width = Pattern.compile("\\bcode\\s+VARCHAR\\((\\d+)\\)", Pattern.CASE_INSENSITIVE)
                    .matcher(introduced);
            assertTrue(
                    width.find(),
                    "no VARCHAR width for audit_action.code in " + dialect + "'s introduction migration - the"
                            + " scan expected the verb to be a bounded string");
            int widest = mysql.stream().mapToInt(String::length).max().orElseThrow();
            assertTrue(
                    widest <= Integer.parseInt(width.group(1)),
                    "the widest seeded verb is " + widest + " characters while " + dialect
                            + " declares audit_action.code as VARCHAR(" + width.group(1)
                            + ") - the seed would be refused at migration time");
        }
    }

    /**
     * The structural half: the migration that introduces the table also drops the CHECK it replaced and
     * declares the key, and no later migration puts a CHECK over {@code action} back. On SQLite the foreign
     * key alone would be unenforced on a default connection - the pragma is per connection - so that dialect
     * also installs the triggers that make the vocabulary a schema fact there; this pins that it does.
     */
    @Test
    void theReferenceTableReplacesTheCheckAndIsBackedByAForeignKeyInBothDialects() throws IOException {
        int mysqlIntro = introductionVersion("mysql");
        int sqliteIntro = introductionVersion("sqlite");
        assertEquals(
                mysqlIntro,
                sqliteIntro,
                "the dialects introduce audit_action at different versions, so an upgrade of one engine has a"
                        + " table the other does not at the same point");
        String mysql = resource("db/migration/mysql/" + migrations("mysql").get(mysqlIntro));
        String sqlite = resource("db/migration/sqlite/" + migrations("sqlite").get(sqliteIntro));
        assertTrue(
                mysql.contains("DROP CHECK ck_audit_event_action"),
                "the mysql introduction migration no longer drops ck_audit_event_action, so the CHECK outlives"
                        + " the table that now holds the list");
        for (String dialect : List.of("mysql", "sqlite")) {
            String introduced = resource(
                    "db/migration/" + dialect + "/" + migrations(dialect).get(mysqlIntro));
            assertTrue(
                    introduced.contains("FOREIGN KEY (action) REFERENCES audit_action (code)"),
                    dialect + "'s introduction migration does not declare the key from audit_event.action to"
                            + " audit_action.code - the reference table would then be documentation only");
        }
        assertTrue(
                sqlite.contains("CREATE TRIGGER"),
                "SQLite enforces a foreign key only on a connection that enabled PRAGMA foreign_keys=ON, so the"
                        + " migration has to install the triggers that hold on every connection; without them a"
                        + " default connection accepts any verb");
        for (String dialect : List.of("mysql", "sqlite")) {
            for (Map.Entry<Integer, String> migration : migrations(dialect).entrySet()) {
                if (migration.getKey() <= mysqlIntro) {
                    continue;
                }
                String later = resource("db/migration/" + dialect + "/" + migration.getValue());
                assertFalse(
                        later.contains("CHECK (action IN"),
                        "migration " + dialect + "/" + migration.getValue()
                                + " puts the vocabulary back under a CHECK after it moved to audit_action - a new"
                                + " verb would again cost a rebuild of the chain table");
            }
        }
    }

    /** action -> the simple class names that declare it as a public static String constant. */
    private static Map<String, List<String>> writtenActions() {
        Map<String, List<String>> out = new TreeMap<>();
        for (Class<?> writer : chainWriters()) {
            for (Field field : writer.getFields()) {
                if (!Modifier.isStatic(field.getModifiers()) || field.getType() != String.class) {
                    continue;
                }
                try {
                    String value = (String) field.get(null);
                    // Collected by "dotted token", not by the shape rule below: if the shape filtered what is
                    // collected, a verb written as Identity.Login would leave the scan entirely and the shape
                    // claim would have nothing to look at (measured 2026-11-04).
                    if (value.indexOf('.') > 0 && !value.contains(" ") && !value.contains("/")) {
                        out.computeIfAbsent(value, _ -> new ArrayList<>()).add(writer.getSimpleName());
                    }
                } catch (IllegalAccessException unreadable) {
                    throw new IllegalStateException(
                            "cannot read " + writer.getName() + "." + field.getName(), unreadable);
                }
            }
        }
        return out;
    }

    /**
     * Production classes that can put a row on the chain: the ones that hold an {@code AuditRecorder}, plus the
     * {@code core.usecase} classes that hand the append to one of them through a field.
     *
     * <p>The second half is the transfer directions since they share {@code TransferRecorder}: the action constants
     * still live on {@code PushFileUseCase} and {@code PullFileUseCase}, but the append call moved into the helper,
     * so a scan that stopped at the direct field would declare the four transfer verbs unwritten. The field edge is
     * followed only inside {@code core.usecase}, where a shared writer is the shape: a control-plane class holds use
     * cases as entry points, and following those edges would make every controller a "chain writer" and read its
     * unrelated dotted constants (OidcController's session attribute names one) as audit verbs.
     *
     * <p>The packages come from the imported bytecode; the field check is plain reflection, because the value has
     * to be read the same way anyway.
     */
    private static List<Class<?>> chainWriters() {
        List<Class<?>> candidates = new ArrayList<>();
        for (JavaClass clazz : CLASSES) {
            String pack = clazz.getPackageName();
            if (!pack.startsWith("com.lightningpom") || pack.startsWith("com.lightningpom.protocol")) {
                continue;
            }
            try {
                candidates.add(Class.forName(
                        clazz.getName(), false, AuditActionVocabularyInventoryTest.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError _) {
                // Not on this module's classpath, so this scan cannot read it either way.
            }
        }
        Set<Class<?>> direct = new LinkedHashSet<>();
        for (Class<?> candidate : candidates) {
            for (Field field : candidate.getDeclaredFields()) {
                if (AuditRecorder.class.isAssignableFrom(field.getType())) {
                    direct.add(candidate);
                    break;
                }
            }
        }
        Set<Class<?>> writers = new LinkedHashSet<>(direct);
        for (Class<?> candidate : candidates) {
            if (!(candidate.getPackageName().equals("com.lightningpom.core.usecase")
                    || candidate.getPackageName().endsWith(".core.usecase"))) {
                continue;
            }
            for (Field field : candidate.getDeclaredFields()) {
                if (direct.contains(field.getType())) {
                    writers.add(candidate);
                    break;
                }
            }
        }
        return new ArrayList<>(writers);
    }

    /** The text of one production source file, resolved from either the repo root or the module directory. */
    private static String sourceOf(String fromRoot, String fileName) throws IOException {
        Path here = Path.of(System.getProperty("user.dir"));
        List<Path> roots =
                Files.isDirectory(here.resolve("next-archtests")) ? List.of(here) : List.of(here, here.getParent());
        for (Path root : roots) {
            Path file = root.resolve(fromRoot).resolve(fileName);
            if (Files.isRegularFile(file)) {
                return Files.readString(file, StandardCharsets.UTF_8);
            }
        }
        throw new UncheckedIOException(new IOException("cannot find " + fromRoot + "/" + fileName + " from " + here));
    }

    /** A module's production source root, resolved the same way {@link #sourceOf} resolves its file. */
    private static Path productionRoot(String module) throws IOException {
        Path here = Path.of(System.getProperty("user.dir"));
        List<Path> roots =
                Files.isDirectory(here.resolve("next-archtests")) ? List.of(here) : List.of(here, here.getParent());
        for (Path root : roots) {
            Path dir = root.resolve(module).resolve("src").resolve("main").resolve("java");
            if (Files.isDirectory(dir)) {
                return dir;
            }
        }
        throw new UncheckedIOException(new IOException("cannot find " + module + " production sources from " + here));
    }

    /**
     * The verbs the migrations seed into {@code audit_action}, in version order: V43 introduces the table and
     * every later migration that adds a verb appends its own INSERT in the same shape, so the read walks the
     * directory rather than naming one file. The INSERT shape is the contract; a migration that seeds a verb
     * another way is invisible here and turns the equality above red, which is the complaint to act on.
     */
    private static Set<String> seededActions(String dialect) throws IOException {
        Pattern insert = Pattern.compile("INSERT INTO audit_action \\(code\\) VALUES(.*?);", Pattern.DOTALL);
        Pattern delete = Pattern.compile("DELETE FROM audit_action WHERE code = '([^']+)'");
        Pattern quoted = Pattern.compile("'([^']+)'");
        Set<String> out = new TreeSet<>();
        for (String migration : migrations(dialect).values()) {
            String sql = resource("db/migration/" + dialect + "/" + migration);
            Matcher statements = insert.matcher(sql);
            while (statements.find()) {
                Matcher value = quoted.matcher(statements.group(1));
                while (value.find()) {
                    assertTrue(
                            out.add(value.group(1)),
                            migration + " seeds " + value.group(1) + " after an earlier migration already did -"
                                    + " the primary key would refuse the repeated row at migration time");
                }
            }
            // A migration that retires a verb removes its seed row; the scan follows the same order so the
            // vocabulary is the final set, not every verb ever inserted.
            Matcher removed = delete.matcher(sql);
            while (removed.find()) {
                out.remove(removed.group(1));
            }
        }
        return out;
    }

    /** The first migration version whose file creates the reference table. */
    private static int introductionVersion(String dialect) throws IOException {
        for (Map.Entry<Integer, String> migration : migrations(dialect).entrySet()) {
            if (resource("db/migration/" + dialect + "/" + migration.getValue())
                    .contains("CREATE TABLE audit_action")) {
                return migration.getKey();
            }
        }
        throw new AssertionError("no " + dialect + " migration creates audit_action - the vocabulary has no"
                + " reference table in the tree this scan is reading");
    }

    /**
     * The .sql files of one dialect in version order, read off the built resources directory on disk. The
     * classpath is not listable once the module has been packaged (the trap {@code BoundedColumnInventoryTest}
     * documents), and the classloader read of a single file still has to be what Flyway would load.
     */
    private static TreeMap<Integer, String> migrations(String dialect) throws IOException {
        Path dir = null;
        Path here = Path.of(System.getProperty("user.dir"));
        List<Path> roots = new ArrayList<>();
        roots.add(here);
        if (here.getParent() != null) {
            roots.add(here.getParent());
        }
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            try (var modules = Files.list(root)) {
                dir = modules.map(module -> module.resolve("target")
                                .resolve("classes")
                                .resolve("db")
                                .resolve("migration")
                                .resolve(dialect))
                        .filter(Files::isDirectory)
                        .findFirst()
                        .orElse(null);
            }
            if (dir != null) {
                break;
            }
        }
        assertTrue(
                dir != null,
                "no */target/classes/db/migration/" + dialect + " on disk - the module whose migrations this"
                        + " class reads was not built here, so the scan would be comparing nothing");
        TreeMap<Integer, String> out = new TreeMap<>();
        try (var files = Files.list(dir)) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".sql"))
                    .toList()) {
                String name = file.getFileName().toString();
                out.put(Integer.parseInt(name.substring(1, name.indexOf("__"))), name);
            }
        }
        return out;
    }

    private static int declaredActionWidth(String dialect) {
        String sql = resource("db/migration/" + dialect + "/V1__baseline.sql");
        Matcher m = Pattern.compile("\\baction\\s+VARCHAR\\((\\d+)\\)", Pattern.CASE_INSENSITIVE)
                .matcher(sql);
        assertTrue(
                m.find(),
                "no VARCHAR width declared for action in " + dialect + "'s baseline - the scan"
                        + " expected the column to be a bounded string");
        return Integer.parseInt(m.group(1));
    }

    private static String resource(String path) {
        try (InputStream in =
                AuditActionVocabularyInventoryTest.class.getClassLoader().getResourceAsStream(path)) {
            assertTrue(in != null, "cannot read " + path + " from the classpath");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException lost) {
            throw new IllegalStateException("cannot read " + path, lost);
        }
    }
}
