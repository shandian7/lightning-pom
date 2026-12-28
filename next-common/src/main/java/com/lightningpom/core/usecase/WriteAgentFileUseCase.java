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
package com.lightningpom.core.usecase;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import java.time.Instant;

/**
 * The agent's write face. Content never enters the audit chain; the event names the action and the
 * path, and the gateway carries the bytes. Every action is one explicit operation, confined to the agent's
 * roots by the agent itself.
 */
public final class WriteAgentFileUseCase {

    public static final Action ACTION = Action.MANAGE_FILES;
    public static final String WRITE_ACTION = "agent.file.write";
    public static final String DELETE_ACTION = "agent.file.delete";
    public static final String RENAME_ACTION = "agent.file.rename";
    public static final String CHMOD_ACTION = "agent.file.chmod";

    private final AgentStore agents;
    private final FileWriteGateway writes;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final AuditGapCounter gaps;

    public WriteAgentFileUseCase(
            AgentStore agents,
            FileWriteGateway writes,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            AuditGapCounter gaps) {
        this.agents = agents;
        this.writes = writes;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.gaps = gaps;
    }

    public String writeText(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            String rootId,
            String path,
            String content,
            Instant now) {
        AgentRecord agent = agent(caller, tenant, agentId);
        String backup = writes.writeText(agent, rootId, path, content);
        record(caller, tenant, agentId, WRITE_ACTION, path, now);
        return backup;
    }

    public void mkdir(Principal caller, TenantId tenant, AgentId agentId, String rootId, String path, Instant now) {
        AgentRecord agent = agent(caller, tenant, agentId);
        writes.mkdir(agent, rootId, path);
        record(caller, tenant, agentId, WRITE_ACTION, path, now);
    }

    public void rename(
            Principal caller,
            TenantId tenant,
            AgentId agentId,
            String rootId,
            String path,
            String targetPath,
            Instant now) {
        AgentRecord agent = agent(caller, tenant, agentId);
        writes.rename(agent, rootId, path, targetPath);
        record(caller, tenant, agentId, RENAME_ACTION, path + " -> " + targetPath, now);
    }

    public void delete(Principal caller, TenantId tenant, AgentId agentId, String rootId, String path, Instant now) {
        AgentRecord agent = agent(caller, tenant, agentId);
        writes.delete(agent, rootId, path);
        record(caller, tenant, agentId, DELETE_ACTION, path, now);
    }

    public void chmod(
            Principal caller, TenantId tenant, AgentId agentId, String rootId, String path, String mode, Instant now) {
        AgentRecord agent = agent(caller, tenant, agentId);
        writes.chmod(agent, rootId, path, mode);
        record(caller, tenant, agentId, CHMOD_ACTION, path + " " + mode, now);
    }

    private AgentRecord agent(Principal caller, TenantId tenant, AgentId agentId) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        RoleBasedAuthorizer.requireRow(caller, ACTION, ResourceType.AGENT, tenant, agentId.value(), null);
        return agents.findById(tenant, agentId)
                .orElseThrow(() -> new AgentNotFoundException("no such agent in this tenant"));
    }

    private void record(Principal caller, TenantId tenant, AgentId agentId, String verb, String detail, Instant now) {
        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        tenant, caller.id(), verb, AuditTargets.AGENT + agentId, AuditDetails.of("path", detail), now));
                return null;
            });
        } catch (RuntimeException failed) {
            // The write already landed on the machine; a rolled-back append is the loss the chain cannot see.
            gaps.record();
            Failures.rethrow(failed);
        }
    }
}
