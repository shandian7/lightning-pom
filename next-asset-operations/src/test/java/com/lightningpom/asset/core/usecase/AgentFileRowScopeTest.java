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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.core.usecase.WriteAgentFileUseCase;
import com.lightningpom.protocol.FileEntry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Reading and writing a machine's files must honour the same AGENT row scope as every other machine action. */
class AgentFileRowScopeTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT_ID = AgentId.random();
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Instant NOW = Instant.parse("2026-11-16T12:00:00Z");

    @AfterEach
    void clear() {
        PermissionContext.clear();
    }

    @Test
    void aBrowseOutsideTheScopeIsRefusedBeforeTheGatewayIsAsked() {
        PermissionContext.set(scopedAwayFromTheAgent());
        RecordedScope scope = new RecordedScope();
        BrowseAgentFilesUseCase browse = new BrowseAgentFilesUseCase(new Agents(), new BrowseGateway(scope));

        assertThrows(RowScopeDeniedException.class, () -> browse.roots(OWNER, TENANT, AGENT_ID));
        assertThrows(RowScopeDeniedException.class, () -> browse.list(OWNER, TENANT, AGENT_ID, "root", "", 10));
        assertThrows(
                RowScopeDeniedException.class, () -> browse.readText(OWNER, TENANT, AGENT_ID, "root", "a.txt", 0, 10));
        scope.assertUntouched();
    }

    @Test
    void aWriteOutsideTheScopeIsRefusedBeforeTheGatewayIsAsked() {
        PermissionContext.set(scopedAwayFromTheAgent());
        RecordedScope scope = new RecordedScope();
        WriteAgentFileUseCase write = new WriteAgentFileUseCase(
                new Agents(),
                new WriteGateway(scope),
                new RecordingAudit(),
                new UnitOfWork() {
                    @Override
                    public <T> T run(Supplier<T> work) {
                        return work.get();
                    }
                },
                new AuditGapCounter());

        assertThrows(
                RowScopeDeniedException.class,
                () -> write.writeText(OWNER, TENANT, AGENT_ID, "root", "a.txt", "payload", NOW));
        assertThrows(RowScopeDeniedException.class, () -> write.delete(OWNER, TENANT, AGENT_ID, "root", "a.txt", NOW));
        scope.assertUntouched();
    }

    private static PermissionSnapshot scopedAwayFromTheAgent() {
        Map<ResourceType, ResolvedScope> scopes = Map.of(ResourceType.AGENT, ResolvedScope.empty());
        return new PermissionSnapshot(
                Set.of(Action.READ_FILES, Action.MANAGE_FILES), Set.of(), Set.of(), scopes, false, List.of());
    }

    private static final class Agents extends StubAgentStore {
        Agents() {
            super(new AgentRecord(AGENT_ID, TENANT, "edge-1", "00", "1.0", NOW, NOW, null, SubjectKind.AGENT));
        }

        @Override
        public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
            return id.equals(AGENT_ID) ? Optional.of(agents.getFirst()) : Optional.empty();
        }
    }

    private static final class RecordedScope {
        private boolean touched;

        void assertUntouched() {
            if (touched) {
                throw new AssertionError("the gateway was reached for a row outside the caller's scope");
            }
        }
    }

    private static final class BrowseGateway implements FileBrowseGateway {
        private final RecordedScope scope;

        BrowseGateway(RecordedScope scope) {
            this.scope = scope;
        }

        @Override
        public List<FileEntry> roots(AgentRecord agent) {
            scope.touched = true;
            return List.of();
        }

        @Override
        public Listing list(AgentRecord agent, String rootId, String path, int limit) {
            scope.touched = true;
            return new Listing(List.of(), false);
        }

        @Override
        public Text readText(AgentRecord agent, String rootId, String path, long offset, int limit) {
            scope.touched = true;
            return new Text("", 0, false, false);
        }
    }

    private static final class WriteGateway implements FileWriteGateway {
        private final RecordedScope scope;

        WriteGateway(RecordedScope scope) {
            this.scope = scope;
        }

        @Override
        public String writeText(AgentRecord agent, String rootId, String path, String content) {
            scope.touched = true;
            return null;
        }

        @Override
        public void mkdir(AgentRecord agent, String rootId, String path) {
            scope.touched = true;
        }

        @Override
        public void rename(AgentRecord agent, String rootId, String path, String targetPath) {
            scope.touched = true;
        }

        @Override
        public void delete(AgentRecord agent, String rootId, String path) {
            scope.touched = true;
        }

        @Override
        public void chmod(AgentRecord agent, String rootId, String path, String mode) {
            scope.touched = true;
        }
    }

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
