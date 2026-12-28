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
package com.lightningpom.client.execution;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.failure.Failures;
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
import java.util.Objects;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * The agent's file face (browse, write, delete, pull, push, cancel), reached over the access gateway's
 * internal door.
 *
 * <p>A pull is answered with the file's bytes and its declared size and digest in headers, because the
 * bytes and the claim about them have to be read together. A push travels the other way with the bytes in
 * the body and the declaration beside them.
 */
public final class RemoteFileGateway
        implements FileBrowseGateway,
                FileWriteGateway,
                FileDeleteGateway,
                FilePullGateway,
                FilePushGateway,
                FileTransferControl {

    private final RestClient http;

    public RemoteFileGateway(RestClient.Builder builder, String baseUrl) {
        this.http = builder.baseUrl(baseUrl).build();
    }

    @Override
    public List<FileEntry> roots(AgentRecord agent) {
        return call(
                "FileBrowseGateway.roots",
                () -> http.post()
                        .uri("/internal/file-gateway/browse/roots")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(ref(agent))
                        .retrieve()
                        .body(new ParameterizedTypeReference<List<FileEntry>>() {}));
    }

    @Override
    public Listing list(AgentRecord agent, String rootId, String path, int limit) {
        return call(
                "FileBrowseGateway.list",
                () -> http.post()
                        .uri("/internal/file-gateway/browse/list")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new BrowseListRequest(ref(agent), rootId, path, limit))
                        .retrieve()
                        .body(Listing.class));
    }

    @Override
    public Text readText(AgentRecord agent, String rootId, String path, long offset, int limit) {
        return call(
                "FileBrowseGateway.readText",
                () -> http.post()
                        .uri("/internal/file-gateway/browse/read-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new BrowseReadRequest(ref(agent), rootId, path, offset, limit))
                        .retrieve()
                        .body(Text.class));
    }

    @Override
    public String writeText(AgentRecord agent, String rootId, String path, String content) {
        return call(
                        "FileWriteGateway.writeText",
                        () -> http.post()
                                .uri("/internal/file-gateway/write/write-text")
                                .contentType(MediaType.APPLICATION_JSON)
                                .body(new WriteTextRequest(ref(agent), rootId, path, content))
                                .retrieve()
                                .body(TextWritten.class))
                .written();
    }

    @Override
    public void mkdir(AgentRecord agent, String rootId, String path) {
        postWrite(
                "FileWriteGateway.mkdir",
                "/internal/file-gateway/write/mkdir",
                new WritePathRequest(ref(agent), rootId, path));
    }

    @Override
    public void rename(AgentRecord agent, String rootId, String path, String targetPath) {
        postWrite(
                "FileWriteGateway.rename",
                "/internal/file-gateway/write/rename",
                new RenameRequest(ref(agent), rootId, path, targetPath));
    }

    @Override
    public void delete(AgentRecord agent, String rootId, String path) {
        postWrite(
                "FileWriteGateway.delete",
                "/internal/file-gateway/write/delete",
                new WritePathRequest(ref(agent), rootId, path));
    }

    @Override
    public void chmod(AgentRecord agent, String rootId, String path, String mode) {
        postWrite(
                "FileWriteGateway.chmod",
                "/internal/file-gateway/write/chmod",
                new ChmodRequest(ref(agent), rootId, path, mode));
    }

    @Override
    public void delete(AgentRecord agent, FileDelete delete) {
        call(
                "FileDeleteGateway.delete",
                () -> http.post()
                        .uri("/internal/file-gateway/delete")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new DeleteFileRequest(ref(agent), delete.rootId(), delete.relativePath()))
                        .retrieve()
                        .toBodilessEntity());
    }

    @Override
    public Pulled pull(AgentRecord agent, FilePull pull) {
        ResponseEntity<byte[]> answer = call(
                "FilePullGateway.pull",
                () -> http.post()
                        .uri("/internal/file-gateway/pull")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new PullRequest(ref(agent), pull.transferId(), pull.rootId(), pull.relativePath()))
                        .retrieve()
                        .toEntity(byte[].class));
        String size = answer.getHeaders().getFirst("X-LightningPom-File-Size");
        String sha = answer.getHeaders().getFirst("X-LightningPom-File-Sha256");
        if (size == null || sha == null) {
            throw new IllegalStateException("the gateway's pull answer carried no size or digest");
        }
        Path destination = Objects.requireNonNull(pull.destination(), "pull destination");
        try {
            byte[] body = answer.getBody();
            byte[] bytes = body == null ? new byte[0] : body;
            Files.write(destination, bytes);
        } catch (IOException failed) {
            throw new IllegalStateException("the pulled file could not be published", failed);
        }
        return new Pulled(destination, Long.parseLong(size), OpaqueBytes.fromHex(sha));
    }

    @Override
    public Pushed push(AgentRecord agent, FilePush push) {
        byte[] content;
        try {
            content = Files.readAllBytes(push.source());
        } catch (IOException unreadable) {
            throw new IllegalStateException("the file to push could not be read", unreadable);
        }
        PushedView answer = call(
                "FilePushGateway.push",
                () -> http.post()
                        .uri("/internal/file-gateway/push")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new PushRequest(
                                ref(agent),
                                push.transferId(),
                                push.rootId(),
                                push.relativePath(),
                                push.sizeBytes(),
                                push.sha256().toHex(),
                                push.replaceExisting(),
                                content))
                        .retrieve()
                        .body(PushedView.class));
        return new Pushed(answer.transferId(), answer.sizeBytes(), OpaqueBytes.fromHex(answer.sha256Hex()));
    }

    @Override
    public boolean cancel(AgentRecord agent, String transferId, String reason) {
        CancelView answer = call(
                "FileTransferControl.cancel",
                () -> http.post()
                        .uri("/internal/file-gateway/cancel")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new CancelRequest(ref(agent), transferId, reason))
                        .retrieve()
                        .body(CancelView.class));
        return answer != null && answer.cancelled();
    }

    private void postWrite(String operation, String path, Object body) {
        call(
                operation,
                () -> http.post()
                        .uri(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity());
    }

    private <T> T call(String operation, java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientException failure) {
            return Failures.rethrow(ExecutionErrorDecoder.file(operation, failure));
        }
    }

    private static RemoteDockerGateway.AgentRef ref(AgentRecord agent) {
        return new RemoteDockerGateway.AgentRef(
                agent.tenant().toString(), agent.id().toString());
    }

    public record BrowseListRequest(RemoteDockerGateway.AgentRef agent, String rootId, String path, int limit) {}

    public record BrowseReadRequest(
            RemoteDockerGateway.AgentRef agent, String rootId, String path, long offset, int limit) {}

    public record WriteTextRequest(RemoteDockerGateway.AgentRef agent, String rootId, String path, String content) {}

    public record TextWritten(String written) {}

    public record WritePathRequest(RemoteDockerGateway.AgentRef agent, String rootId, String path) {}

    public record RenameRequest(RemoteDockerGateway.AgentRef agent, String rootId, String path, String targetPath) {}

    public record ChmodRequest(RemoteDockerGateway.AgentRef agent, String rootId, String path, String mode) {}

    public record DeleteFileRequest(RemoteDockerGateway.AgentRef agent, String rootId, String relativePath) {}

    public record PullRequest(
            RemoteDockerGateway.AgentRef agent, String transferId, String rootId, String relativePath) {}

    public record PushRequest(
            RemoteDockerGateway.AgentRef agent,
            String transferId,
            String rootId,
            String relativePath,
            long sizeBytes,
            String sha256Hex,
            boolean replaceExisting,
            byte[] content) {}

    public record PushedView(String transferId, long sizeBytes, String sha256Hex) {}

    public record CancelRequest(RemoteDockerGateway.AgentRef agent, String transferId, String reason) {}

    public record CancelView(boolean cancelled) {}
}
