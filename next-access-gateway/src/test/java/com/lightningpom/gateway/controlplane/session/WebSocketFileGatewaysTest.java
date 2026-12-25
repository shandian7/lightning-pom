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
package com.lightningpom.gateway.controlplane.session;

import static com.lightningpom.core.port.FileDeleteGateway.FileDelete;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileDeleteResult;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.FileWriteAction;
import com.lightningpom.protocol.FileWriteRequest;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.MsgType;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * The three file gateways that were still at zero: the browse reads, the write actions and the delete verdict.
 *
 * <p>Each one owns the same promise - only a live, authenticated session with the files capability may be
 * asked; a refusal keeps the agent's own code; a socket that dies mid-answer is {@code AgentUnreachable},
 * never a hang. The tests pin those decisions by mocking the session at the frame boundary, exactly as
 * {@link WebSocketBuildGatewayTest} does for the build frames.
 */
class WebSocketFileGatewaysTest {

    private static final AgentId AGENT = new AgentId(UUID.randomUUID());
    private static final AgentRecord RECORD = new AgentRecord(
            AGENT,
            com.lightningpom.core.TenantId.STANDALONE,
            "web-01",
            "00".repeat(32),
            "1.0.0",
            Instant.now(),
            Instant.now(),
            null,
            SubjectKind.AGENT);

    @Test
    void browseReadsCarryTheAgentsAnswerAndTheFrameIsSent() {
        Recording recording = recording();
        when(recording.session.stageFileManage(anyString()))
                .thenReturn(CompletableFuture.completedFuture(new FileManageResult(
                        "r1", true, null, null, List.of(entry("a.txt")), "hello", 5L, false, false)));

        WebSocketFileBrowseGateway gateway = new WebSocketFileBrowseGateway(recording.handler, Duration.ofSeconds(5));
        assertEquals(
                List.of("a.txt"),
                gateway.roots(RECORD).stream().map(FileEntry::name).toList());
        assertEquals(
                "a.txt",
                gateway.list(RECORD, "root", "/tmp", 10).entries().getFirst().name());
        assertEquals(
                "hello", gateway.readText(RECORD, "root", "/tmp/a.txt", 0, 100).text());

        ArgumentCaptor<MsgType> types = ArgumentCaptor.forClass(MsgType.class);
        verify(recording.session, org.mockito.Mockito.atLeastOnce()).send(types.capture(), any());
        assertTrue(types.getAllValues().contains(MsgType.FILE_MANAGE_REQUEST));
    }

    @Test
    void browseKeepsTheAgentsRefusalAsItsOwnCode() {
        Recording recording = recording();
        when(recording.session.stageFileManage(anyString()))
                .thenReturn(CompletableFuture.completedFuture(new FileManageResult(
                        "r1", false, ErrorCode.NO_SUCH_FILE, "no such file", List.of(), null, 0, false, false)));
        WebSocketFileBrowseGateway gateway = new WebSocketFileBrowseGateway(recording.handler, Duration.ofSeconds(5));

        FileTransferRejectedException rejection =
                assertThrows(FileTransferRejectedException.class, () -> gateway.roots(RECORD));
        assertEquals(ErrorCode.NO_SUCH_FILE, rejection.code());
        assertEquals("no such file", rejection.getMessage());
    }

    @Test
    void browseNeedsALiveFilesSessionBeforeAnythingIsSent() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.empty());
        WebSocketFileBrowseGateway gateway = new WebSocketFileBrowseGateway(handler, Duration.ofSeconds(5));

        assertThrows(AgentUnreachableException.class, () -> gateway.roots(RECORD));
    }

    @Test
    void writeActionsAreSentAndTheBackupPathComesBack() {
        Recording recording = recording();
        when(recording.session.stageFileWrite(anyString()))
                .thenReturn(CompletableFuture.completedFuture(FileWriteResult.ok("r1", "backups/a.txt~")));
        WebSocketFileWriteGateway gateway = new WebSocketFileWriteGateway(recording.handler, Duration.ofSeconds(5));

        assertEquals("backups/a.txt~", gateway.writeText(RECORD, "root", "/tmp/a.txt", "body"));
        gateway.mkdir(RECORD, "root", "/tmp/dir");
        gateway.rename(RECORD, "root", "/tmp/a.txt", "/tmp/b.txt");
        gateway.delete(RECORD, "root", "/tmp/b.txt");
        gateway.chmod(RECORD, "root", "/tmp/a.txt", "0644");

        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        verify(recording.session, org.mockito.Mockito.times(5))
                .send(org.mockito.ArgumentMatchers.eq(MsgType.FILE_WRITE_REQUEST), bodies.capture());
        assertTrue(bodies.getAllValues().getFirst() instanceof FileWriteRequest);
        assertEquals(
                FileWriteAction.WRITE_TEXT,
                ((FileWriteRequest) bodies.getAllValues().getFirst()).action());
    }

    @Test
    void writeKeepsTheAgentsRefusalInsteadOfReportingSuccess() {
        Recording recording = recording();
        when(recording.session.stageFileWrite(anyString()))
                .thenReturn(CompletableFuture.completedFuture(
                        FileWriteResult.refused("r1", ErrorCode.NOT_SUPPORTED, "read-only root")));
        WebSocketFileWriteGateway gateway = new WebSocketFileWriteGateway(recording.handler, Duration.ofSeconds(5));

        FileTransferRejectedException rejection = assertThrows(
                FileTransferRejectedException.class, () -> gateway.writeText(RECORD, "root", "/tmp/a.txt", "body"));
        assertEquals(ErrorCode.NOT_SUPPORTED, rejection.code());
    }

    @Test
    void deleteWaitsForTheVerdictAndAnswersWithIt() {
        Recording recording = recording();
        BlockingQueue<com.lightningpom.protocol.TransferFrame> replies = new LinkedBlockingQueue<>();
        when(recording.session.transfersFor(anyString())).thenReturn(replies);
        doNothing().when(recording.session).finishTransfer(anyString());
        String transferId = UUID.randomUUID().toString();
        replies.add(FileDeleteResult.deleted(transferId));
        WebSocketFileDeleteGateway gateway = new WebSocketFileDeleteGateway(recording.handler);

        gateway.delete(RECORD, new FileDelete("root", "old.txt"));

        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        verify(recording.session).send(org.mockito.ArgumentMatchers.eq(MsgType.FILE_DELETE_REQUEST), bodies.capture());
        assertTrue(bodies.getValue() instanceof com.lightningpom.protocol.FileDeleteRequest);
    }

    @Test
    void deleteSurfacesASessionThatEndedMidVerdict() {
        Recording recording = recording();
        BlockingQueue<com.lightningpom.protocol.TransferFrame> replies = new LinkedBlockingQueue<>();
        when(recording.session.transfersFor(anyString())).thenReturn(replies);
        doNothing().when(recording.session).finishTransfer(anyString());
        String transferId = UUID.randomUUID().toString();
        replies.add(new AgentSession.SessionGone(transferId));
        WebSocketFileDeleteGateway gateway = new WebSocketFileDeleteGateway(recording.handler);

        assertThrows(AgentUnreachableException.class, () -> gateway.delete(RECORD, new FileDelete("root", "old.txt")));
    }

    @Test
    void deleteWithoutTheFilesCapabilityIsRefusedRatherThanSent() {
        AgentSessionHandler handler = mock(AgentSessionHandler.class);
        AgentSession session = mock(AgentSession.class);
        when(session.isAuthenticated()).thenReturn(true);
        when(session.supportsFiles()).thenReturn(false);
        when(handler.sessionFor(AGENT)).thenReturn(Optional.of(session));
        WebSocketFileDeleteGateway gateway = new WebSocketFileDeleteGateway(handler);

        FileTransferRejectedException rejection = assertThrows(
                FileTransferRejectedException.class, () -> gateway.delete(RECORD, new FileDelete("root", "old.txt")));
        assertFalse(rejection.code() == null, "the refusal carries its code");
    }

    private static FileEntry entry(String name) {
        return new FileEntry(
                name,
                "/" + name,
                false,
                5L,
                Instant.parse("2026-11-16T12:00:00Z").toEpochMilli());
    }

    private static Recording recording() {
        return new Recording();
    }

    private static final class Recording {
        private final AgentSessionHandler handler = mock(AgentSessionHandler.class);
        private final AgentSession session = mock(AgentSession.class);

        private Recording() {
            when(session.isAuthenticated()).thenReturn(true);
            when(session.supportsFiles()).thenReturn(true);
            when(handler.sessionFor(AGENT)).thenReturn(Optional.of(session));
        }
    }
}
