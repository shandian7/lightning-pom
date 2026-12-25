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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.asset.controlplane.application.DockerExecApplicationService;
import com.lightningpom.asset.controlplane.application.DockerPullApplicationService;
import com.lightningpom.asset.controlplane.application.DockerPullApplicationService.PullView;
import com.lightningpom.asset.core.usecase.RemoveImageUseCase;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ListDockerImagesUseCase;
import com.lightningpom.core.usecase.ListDockerNetworksUseCase;
import com.lightningpom.core.usecase.ListDockerVolumesUseCase;
import com.lightningpom.core.usecase.OpenDockerLogsUseCase;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

/**
 * What one machine's Docker engine holds, and the transitions an operator may ask of it.
 *
 * <p>The four list GETs are one path per list: a caller that asked for containers should not have to read a
 * discriminator to know what came back. The action POSTs are one path per action rather than one path with an
 * {@code :action} segment, so the surface inventory, the routing table and the audit verb all name the same
 * thing. The log GET is the one read that does not end: it streams until the engine, the caller or this
 * process ends it, which is why its answer is a body written as it arrives rather than a list.
 *
 * <p>Reads are not audited; actions are, and the use case writes that row only after the engine accepted the
 * request.
 *
 * <p>The pull routes answer through {@link DockerPullApplicationService} for the same reason the others answer
 * through a use case: the registry that holds a running pull's state is an adapter's object, and the response
 * should be a view this layer chose rather than that record serialized as it happens to be declared. The four
 * lists are the gateway's answer through their use cases, which this class only folds into a body plus the
 * truncation header; the log stream is handed to {@link DockerLogStreamPump}, which keeps the listener off
 * this thread and writes one NDJSON record per event.
 *
 * <p>The exec routes are the polling half of a terminal: the open answers an id, the GET returns only the chunks
 * after the caller's last sequence, and input, stdin close and cancel are the three writes on that id. They answer
 * through {@link DockerExecApplicationService} for the same reason the pull routes do; the registry that holds a
 * running session is the adapter's, and this layer chooses the view rather than serializing that record.
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/docker")
public class DockerController {

    /** {@code true} when the machine stopped before the list was complete, so a client can say so. */
    public static final String TRUNCATED_HEADER = "X-LightningPom-Truncated";

    /**
     * One JSON object per line, each terminated by a newline. The stream is not an array: a client can read
     * the first log line before the container has written the next one, which is the point of following.
     */
    public static final String LOGS_MEDIA_TYPE = "application/x-ndjson";

    private final ListDockerContainersUseCase containers;
    private final ListDockerImagesUseCase images;
    private final ListDockerNetworksUseCase networks;
    private final ListDockerVolumesUseCase volumes;
    private final ChangeContainerStateUseCase change;
    private final DockerPullApplicationService pulls;
    private final RemoveImageUseCase removeImage;
    private final OpenDockerLogsUseCase logs;
    private final Clock clock;

    public DockerController(
            ListDockerContainersUseCase containers,
            ListDockerImagesUseCase images,
            ListDockerNetworksUseCase networks,
            ListDockerVolumesUseCase volumes,
            ChangeContainerStateUseCase change,
            DockerPullApplicationService pulls,
            RemoveImageUseCase removeImage,
            OpenDockerLogsUseCase logs,
            Clock clock) {
        this.containers = containers;
        this.images = images;
        this.networks = networks;
        this.volumes = volumes;
        this.change = change;
        this.pulls = pulls;
        this.removeImage = removeImage;
        this.logs = logs;
        this.clock = clock;
    }

    @GetMapping("/containers")
    public ResponseEntity<List<ContainerView>> containers(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<DockerContainersResult.Container> listing =
                containers.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new ContainerView(row.id(), row.name(), row.image(), row.state(), row.status()))
                        .toList());
    }

    @GetMapping("/images")
    public ResponseEntity<List<ImageView>> images(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<DockerImagesResult.Image> listing = images.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new ImageView(row.id(), row.repoTags(), row.sizeBytes(), row.createdEpochSeconds()))
                        .toList());
    }

    @GetMapping("/networks")
    public ResponseEntity<List<NetworkView>> networks(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<DockerNetworksResult.Network> listing =
                networks.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new NetworkView(row.id(), row.name(), row.driver(), row.scope()))
                        .toList());
    }

    @GetMapping("/volumes")
    public ResponseEntity<List<VolumeView>> volumes(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<DockerVolumesResult.Volume> listing =
                volumes.list(caller, caller.tenant(), AgentId.parse(agentId));
        return DockerListingResponses.ok(
                listing,
                listing.items().stream()
                        .map(row -> new VolumeView(row.name(), row.driver(), row.mountpoint()))
                        .toList());
    }

    /** Follows one container's log as NDJSON; authorization and refusal happen before the body is committed. */
    @GetMapping(value = "/containers/{containerId}/logs", produces = LOGS_MEDIA_TYPE)
    public ResponseBodyEmitter logs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @RequestParam(defaultValue = "200") int tail,
            @RequestParam(defaultValue = "false") boolean follow,
            HttpServletResponse response) {
        return DockerLogResponses.container(logs, caller, agentId, containerId, tail, follow, response);
    }

    @PostMapping("/containers/{containerId}/start")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void start(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String containerId) {
        apply(caller, agentId, containerId, DockerContainerAction.START, false);
    }

    @PostMapping("/containers/{containerId}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String containerId) {
        apply(caller, agentId, containerId, DockerContainerAction.STOP, false);
    }

    @PostMapping("/containers/{containerId}/restart")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restart(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String containerId) {
        apply(caller, agentId, containerId, DockerContainerAction.RESTART, false);
    }

    @PostMapping("/containers/{containerId}/pause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void pause(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String containerId) {
        apply(caller, agentId, containerId, DockerContainerAction.PAUSE, false);
    }

    @PostMapping("/containers/{containerId}/unpause")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unpause(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String containerId) {
        apply(caller, agentId, containerId, DockerContainerAction.UNPAUSE, false);
    }

    @PostMapping("/containers/{containerId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @RequestParam(defaultValue = "false") boolean force) {
        apply(caller, agentId, containerId, DockerContainerAction.REMOVE, force);
    }

    /**
     * Starts a pull and answers the id to watch, rather than holding the request open for a download's
     * lifetime. The pull itself is audited when it ends, success or failure; the 202 says only "started".
     */
    @PostMapping("/images/pull")
    public ResponseEntity<PullAccepted> pull(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody PullRequest body) {
        UUID pullId = pulls.start(caller, caller.tenant(), AgentId.parse(agentId), body.image(), body.registryHost());
        return ResponseEntity.accepted().body(new PullAccepted(pullId));
    }

    @GetMapping("/images/pulls/{pullId}")
    public PullView pull(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String pullId) {
        return pulls.view(caller, caller.tenant(), AgentId.parse(agentId), pullId);
    }

    @PostMapping("/images/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeImage(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestBody RemoveImageRequest body) {
        removeImage.remove(
                caller, caller.tenant(), AgentId.parse(agentId), body.image(), body.force(), clock.instant());
    }

    private void apply(
            Principal caller, String agentId, String containerId, DockerContainerAction action, boolean force) {
        change.change(caller, caller.tenant(), AgentId.parse(agentId), action, containerId, force, clock.instant());
    }
}
