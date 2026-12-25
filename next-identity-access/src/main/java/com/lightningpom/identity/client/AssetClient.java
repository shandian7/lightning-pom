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
package com.lightningpom.identity.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The script library and the private registries, as the asset-operations service owns them.
 *
 * <p>This is the boundary the identity service reaches across: the rows about scripts and registries live
 * in the service that manages machines, and the routes that expose them live here. A port rather than a
 * direct call is what keeps the dependency a dependency - the identity service names what it needs, and the
 * service that answers is free to move its own rows.
 *
 * <p>Every method carries the caller's {@link Principal} because the owning service is the one that
 * authorizes the write: the identity service does not get to decide what an operator may do to a script.
 */
public interface AssetClient {

    /** Records a script for the caller's tenant. */
    ScriptRecord createScript(
            Principal caller,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant now);

    /** One page of the script library, as the caller's tenant sees it. */
    PageResult<ScriptRecord> pageScripts(Principal caller, String query, PageRequest request);

    /** One script; an id from another tenant is a refusal, not an empty answer. */
    ScriptRecord findScript(Principal caller, UUID id);

    /**
     * Replaces a script's content and refuses when another write landed since the caller read it.
     *
     * @param expectedUpdatedAt the {@code updatedAt} the caller read
     */
    ScriptRecord updateScript(
            Principal caller,
            UUID id,
            String name,
            String description,
            String body,
            ScriptKind kind,
            String defaultArgs,
            Instant expectedUpdatedAt,
            Instant now);

    /** Removes a script; the answer says whether there was one to remove. */
    boolean deleteScript(Principal caller, UUID id, Instant now);

    /**
     * Starts one script run.
     *
     * @return the command run id every later poll is addressed by
     */
    UUID startScript(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now);

    /** One script's execution history, newest first. */
    PageResult<ScriptRun> pageScriptRuns(Principal caller, UUID scriptId, PageRequest request);

    /** One poll of a script run: the row as it stands and the transitions after the cursor. */
    CommandRunView viewScriptRun(Principal caller, UUID scriptId, UUID runId, long after, int limit);

    /** Mints one public door into a script; the plaintext token is in the answer and nowhere else. */
    CreatedTrigger createScriptTrigger(
            Principal caller,
            UUID scriptId,
            String name,
            AgentId agentId,
            Map<String, String> variables,
            Integer minIntervalSeconds,
            Instant expiresAt,
            Instant now);

    /** The doors one script owns. */
    PageResult<ScriptTrigger> pageScriptTriggers(Principal caller, UUID scriptId, PageRequest request);

    /** Closes one door; the answer says whether this call was the one that closed it. */
    RevokedTrigger revokeScriptTrigger(Principal caller, UUID scriptId, UUID triggerId, Instant now);

    /** Records one private registry and seals its credential. */
    DockerRegistry createDockerRegistry(
            Principal caller, TenantId tenant, String host, String username, String secret, Instant now);

    /** One page of the tenant's private registries, without reading any credential back. */
    PageResult<DockerRegistry> pageDockerRegistries(Principal caller, PageRequest request);

    /** Removes one registry row; the owning service authorizes and audits the change. */
    void deleteDockerRegistry(Principal caller, UUID id, Instant now);
}
