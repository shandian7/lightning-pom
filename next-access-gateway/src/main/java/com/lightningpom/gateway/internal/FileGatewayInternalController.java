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
package com.lightningpom.gateway.internal;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.FileBrowseGateway;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FileTransferControl;
import com.lightningpom.core.port.FileWriteGateway;
import com.lightningpom.protocol.FileEntry;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * File browsing, writes, deletion and transfers, as the asset-operations service reaches the agent
 * through the gateway that holds its live session.
 *
 * <p>A transfer in either direction crosses this door: a pull is answered with the file's bytes and its
 * declared size/digest in headers, and a push carries the bytes in the body. The gateway uses a private
 * temporary file as the spool the underlying port requires and removes it before answering.
 */
@RestController
@RequestMapping("/internal/file-gateway")
public class FileGatewayInternalController {

    private final FileBrowseGateway browse;
    private final FileWriteGateway writes;
    private final FileDeleteGateway deletes;
    private final FilePullGateway pulls;
    private final FilePushGateway pushes;
    private final FileTransferControl transfers;
    private final AgentStore agents;

    public FileGatewayInternalController(
            FileBrowseGateway browse,
            FileWriteGateway writes,
            FileDeleteGateway deletes,
            FilePullGateway pulls,
            FilePushGateway pushes,
            FileTransferControl transfers,
            AgentStore agents) {
        this.browse = browse;
        this.writes = writes;
        this.deletes = deletes;
        this.pulls = pulls;
        this.pushes = pushes;
        this.transfers = transfers;
        this.agents = agents;
    }

    /** The root ids the agent configured. */
    @PostMapping("/browse/roots")
    public List<FileEntry> roots(@RequestBody InternalAgentRef ref) {
        return browse.roots(ref.resolve(agents));
    }

    /** One directory's entries. */
    @PostMapping("/browse/list")
    public FileBrowseGateway.Listing list(@RequestBody BrowseListRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return browse.list(agent, request.rootId(), request.path(), request.limit());
    }

    /** A bounded UTF-8 preview of one file. */
    @PostMapping("/browse/read-text")
    public FileBrowseGateway.Text readText(@RequestBody BrowseReadRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        return browse.readText(agent, request.rootId(), request.path(), request.offset(), request.limit());
    }

    /** Writes text to one file; answers what the agent wrote. */
    @PostMapping("/write/write-text")
    public TextWritten writeText(@RequestBody WriteTextRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        String written = writes.writeText(agent, request.rootId(), request.path(), request.content());
        return new TextWritten(written);
    }

    /** Creates one directory. */
    @PostMapping("/write/mkdir")
    public void mkdir(@RequestBody WritePathRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        writes.mkdir(agent, request.rootId(), request.path());
    }

    /** Renames one entry. */
    @PostMapping("/write/rename")
    public void rename(@RequestBody RenameRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        writes.rename(agent, request.rootId(), request.path(), request.targetPath());
    }

    /** Deletes one entry through the write port. */
    @PostMapping("/write/delete")
    public void deletePath(@RequestBody WritePathRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        writes.delete(agent, request.rootId(), request.path());
    }

    /** Changes one entry's mode. */
    @PostMapping("/write/chmod")
    public void chmod(@RequestBody ChmodRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        writes.chmod(agent, request.rootId(), request.path(), request.mode());
    }

    /** Removes one file through the delete port. */
    @PostMapping("/delete")
    public void deleteFile(@RequestBody DeleteFileRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        deletes.delete(agent, new FileDeleteGateway.FileDelete(request.rootId(), request.relativePath()));
    }

    /**
     * Pulls one file off the agent and answers with its bytes. The size and SHA-256 the agent declared
     * travel in headers, because the bytes and the claim about them have to be read together.
     */
    @PostMapping("/pull")
    public ResponseEntity<byte[]> pull(@RequestBody PullRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        Path directory = null;
        try {
            directory = Files.createTempDirectory("lightningpom-pull-");
            Path destination = directory.resolve("payload");
            FilePullGateway.Pulled pulled = pulls.pull(
                    agent,
                    new FilePullGateway.FilePull(
                            request.transferId(), request.rootId(), request.relativePath(), destination));
            byte[] bytes = Files.readAllBytes(pulled.destination());
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .header("X-LightningPom-Transfer-Id", request.transferId())
                    .header("X-LightningPom-File-Size", Long.toString(pulled.sizeBytes()))
                    .header("X-LightningPom-File-Sha256", pulled.sha256().toHex())
                    .body(bytes);
        } catch (IOException failed) {
            throw new IllegalStateException("the gateway could not spool the pulled file", failed);
        } finally {
            deleteDirectory(directory);
        }
    }

    /** Pushes one file's bytes to the agent from a private temporary spool. */
    @PostMapping("/push")
    public PushedView push(@RequestBody PushRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        Path directory = null;
        try {
            directory = Files.createTempDirectory("lightningpom-push-");
            Path source = directory.resolve("payload");
            Files.write(source, request.content());
            FilePushGateway.Pushed pushed = pushes.push(
                    agent,
                    new FilePushGateway.FilePush(
                            request.transferId(),
                            source,
                            request.rootId(),
                            request.relativePath(),
                            request.sizeBytes(),
                            OpaqueBytes.fromHex(request.sha256Hex()),
                            request.replaceExisting()));
            return new PushedView(
                    pushed.transferId(), pushed.sizeBytes(), pushed.sha256().toHex());
        } catch (IOException failed) {
            throw new IllegalStateException("the gateway could not spool the pushed file", failed);
        } finally {
            deleteDirectory(directory);
        }
    }

    /** Gives up on one transfer this instance is driving; answers whether it was. */
    @PostMapping("/cancel")
    public CancelView cancel(@RequestBody CancelRequest request) {
        AgentRecord agent = request.agent().resolve(agents);
        boolean cancelled = transfers.cancel(agent, request.transferId(), request.reason());
        return new CancelView(cancelled);
    }

    private static void deleteDirectory(Path directory) {
        if (directory == null) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best effort: the temporary directory is outside the answer path.
                }
            });
        } catch (IOException ignored) {
            // Best effort.
        }
    }

    /** One directory listing request. */
    public record BrowseListRequest(InternalAgentRef agent, String rootId, String path, int limit) {}

    /** One text-preview request. */
    public record BrowseReadRequest(InternalAgentRef agent, String rootId, String path, long offset, int limit) {}

    /** One file write. */
    public record WriteTextRequest(InternalAgentRef agent, String rootId, String path, String content) {}

    /** What the agent wrote for the text write. */
    public record TextWritten(String written) {}

    /** One path that names no second path. */
    public record WritePathRequest(InternalAgentRef agent, String rootId, String path) {}

    /** One rename. */
    public record RenameRequest(InternalAgentRef agent, String rootId, String path, String targetPath) {}

    /** One mode change. */
    public record ChmodRequest(InternalAgentRef agent, String rootId, String path, String mode) {}

    /** One file delete. */
    public record DeleteFileRequest(InternalAgentRef agent, String rootId, String relativePath) {}

    /** One file to pull. */
    public record PullRequest(InternalAgentRef agent, String transferId, String rootId, String relativePath) {}

    /** One file to push; {@code content} arrives base64 in JSON. */
    public record PushRequest(
            InternalAgentRef agent,
            String transferId,
            String rootId,
            String relativePath,
            long sizeBytes,
            String sha256Hex,
            boolean replaceExisting,
            byte[] content) {}

    /** What was actually sent, so the caller records it without hashing again. */
    public record PushedView(String transferId, long sizeBytes, String sha256Hex) {}

    /** One transfer to cancel. */
    public record CancelRequest(InternalAgentRef agent, String transferId, String reason) {}

    /** Whether this instance was driving the transfer and told the peer. */
    public record CancelView(boolean cancelled) {}
}
