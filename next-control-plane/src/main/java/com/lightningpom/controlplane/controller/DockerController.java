package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.application.DockerExecApplicationService;
import com.lightningpom.controlplane.application.DockerExecApplicationService.ExecView;
import com.lightningpom.controlplane.application.DockerPullApplicationService;
import com.lightningpom.controlplane.application.DockerPullApplicationService.PullView;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ChangeContainerStateUseCase;
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ListDockerImagesUseCase;
import com.lightningpom.core.usecase.ListDockerNetworksUseCase;
import com.lightningpom.core.usecase.ListDockerVolumesUseCase;
import com.lightningpom.core.usecase.OpenDockerLogsUseCase;
import com.lightningpom.core.usecase.RemoveImageUseCase;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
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
    private final DockerExecApplicationService execs;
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
            DockerExecApplicationService execs,
            RemoveImageUseCase removeImage,
            OpenDockerLogsUseCase logs,
            Clock clock) {
        this.containers = containers;
        this.images = images;
        this.networks = networks;
        this.volumes = volumes;
        this.change = change;
        this.pulls = pulls;
        this.execs = execs;
        this.removeImage = removeImage;
        this.logs = logs;
        this.clock = clock;
    }

    @GetMapping("/containers")
    public ResponseEntity<List<ContainerView>> containers(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<DockerContainersResult.Container> listing =
                containers.list(caller, caller.tenant(), AgentId.parse(agentId));
        return listing(
                listing,
                listing.items().stream()
                        .map(row -> new ContainerView(row.id(), row.name(), row.image(), row.state(), row.status()))
                        .toList());
    }

    @GetMapping("/images")
    public ResponseEntity<List<ImageView>> images(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<DockerImagesResult.Image> listing = images.list(caller, caller.tenant(), AgentId.parse(agentId));
        return listing(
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
        return listing(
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
        return listing(
                listing,
                listing.items().stream()
                        .map(row -> new VolumeView(row.name(), row.driver(), row.mountpoint()))
                        .toList());
    }

    /**
     * Follows one container's log as it is written.
     *
     * <p>The use case runs on the request thread, so a tail outside its bounds, a caller without
     * {@code READ_DOCKER}, or a machine that cannot serve Docker is refused with the same status the other
     * Docker routes use before a byte of the body is committed. Once the stream has started, a failure is an
     * event ({@code {"failed":"TIMED_OUT"}}), not a new HTTP status: the status line has already gone out and
     * a client that showed only the status would never learn that the engine gave up.
     *
     * <p>The body is NDJSON: one {@code {"text":"..."}} per chunk, then exactly one
     * {@code {"closed":"COMPLETED"}} or {@code {"failed":"..."}}. The emitter is created without an async
     * timeout because a followed container that is quiet is healthy; the stream ends when the engine closes
     * it, the caller disconnects, or {@link DockerLogStreamPump} ends it for a slow reader. The handle is
     * closed on every one of those paths, which is what sends the machine's cancel frame.
     *
     * <p>This is a read: it is granted to {@code READ_DOCKER} and writes no audit event. Watching a workload's
     * output is not an event somebody caused on the machine.
     */
    @GetMapping(value = "/containers/{containerId}/logs", produces = LOGS_MEDIA_TYPE)
    public ResponseBodyEmitter logs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @RequestParam(defaultValue = "200") int tail,
            @RequestParam(defaultValue = "false") boolean follow,
            HttpServletResponse response) {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        DockerLogStream opened =
                logs.open(caller, caller.tenant(), AgentId.parse(agentId), containerId, tail, follow, pump);
        pump.attach(opened);

        // -1 is the emitter's "no timeout": a followed container can be silent for longer than any container
        // default, and silence is not failure here. The pump, not a clock, ends this stream.
        ResponseBodyEmitter emitter = new ResponseBodyEmitter(-1L);
        emitter.onCompletion(pump::cancel);
        emitter.onError(failure -> pump.cancel());
        emitter.onTimeout(pump::cancel);

        return logEmitter(pump, response, emitter);
    }

    /**
     * The body keeps the array shape every client already reads; the fact that the machine stopped early
     * travels in a header. A truncated list that looked complete would be a lie the UI cannot detect - and a
     * body wrapper would be a breaking change for a fact that is advisory.
     */
    /**
     * The one log-stream response shape both container and service logs use. The headers are set before the
     * drain thread exists: the emitter buffers sends made before the handler is initialized, but metadata
     * decided after that would be a race with the first byte. The sink is the pump's writing end - completion
     * and failure go through the emitter so the browser sees the stream end rather than a hung request.
     */
    static ResponseBodyEmitter logEmitter(
            DockerLogStreamPump pump, HttpServletResponse response, ResponseBodyEmitter emitter) {
        response.setContentType(LOGS_MEDIA_TYPE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        pump.start(new DockerLogStreamPump.Sink() {
            @Override
            public void write(byte[] line) throws IOException {
                emitter.send(line);
            }

            @Override
            public void complete() {
                emitter.complete();
            }

            @Override
            public void failed(Throwable cause) {
                emitter.completeWithError(cause);
            }
        });
        return emitter;
    }

    private static <T> ResponseEntity<List<T>> listing(DockerListing<?> listing, List<T> body) {
        return ResponseEntity.ok()
                .header(TRUNCATED_HEADER, Boolean.toString(listing.truncated()))
                .body(body);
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

    /**
     * Opens one interactive exec session and answers the id to poll, rather than holding the request open for the
     * process's lifetime. The open is audited once ({@code docker.exec}) after the machine accepted it; input and
     * output never reach the chain.
     *
     * <p>This is the REST half of a terminal. A WebSocket route would need the same registry and the same
     * bounds; the polling shape is what lets a browser recover from a dropped connection by asking again with
     * the last sequence it saw.
     */
    @PostMapping("/containers/{containerId}/exec")
    public ResponseEntity<ExecAccepted> startExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @RequestBody ExecRequest body) {
        UUID execId =
                execs.start(caller, caller.tenant(), AgentId.parse(agentId), containerId, body.command(), body.user());
        return ResponseEntity.accepted().body(new ExecAccepted(execId));
    }

    /**
     * One poll of an exec session. {@code after} is the last sequence the caller already has, so a poll is
     * incremental and a dropped connection is recovered by repeating the last request rather than replaying the
     * whole transcript.
     *
     * <p>{@code exitCode} appears only after the process exited, {@code failed} only after the session failed or
     * was cancelled, and {@code running} is false once either terminal is known. A session held by another
     * tenant, agent or container answers 404 exactly like one that never existed.
     */
    @GetMapping("/containers/{containerId}/exec/{execId}")
    public ExecView viewExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId,
            @RequestParam(defaultValue = "0") long after) {
        return execs.view(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId, after);
    }

    /** Writes one already-validated text to the process's stdin. 204, because there is nothing to report. */
    @PostMapping("/containers/{containerId}/exec/{execId}/input")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void inputExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId,
            @RequestBody ExecInputRequest body) {
        execs.input(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId, body.text());
    }

    /** Closes stdin, which is an end of input rather than an end of the process. */
    @PostMapping("/containers/{containerId}/exec/{execId}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void closeExecInput(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId) {
        execs.closeInput(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId);
    }

    /** Cancels the session: the process is stopped and its handle released. Idempotent once it ended. */
    @DeleteMapping("/containers/{containerId}/exec/{execId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelExec(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String containerId,
            @PathVariable String execId) {
        execs.cancel(caller, caller.tenant(), AgentId.parse(agentId), containerId, execId);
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

    public record PullRequest(String image, String registryHost) {}

    public record PullAccepted(UUID pullId) {}

    /**
     * The argv and optional user for one exec session. {@code command} is checked here only for the shape that
     * would otherwise become an NPE in the wire record (a missing list or a null argument); the wire record owns
     * the real bounds, so this class does not repeat the numbers.
     */
    public record ExecRequest(List<String> command, String user) {

        public ExecRequest {
            if (command == null) {
                throw new IllegalArgumentException("command must name at least one argument");
            }
            for (int index = 0; index < command.size(); index++) {
                if (command.get(index) == null) {
                    throw new IllegalArgumentException("command[" + index + "] must not be null");
                }
            }
            command = List.copyOf(command);
        }
    }

    public record ExecAccepted(UUID execId) {}

    public record ExecInputRequest(String text) {}

    public record RemoveImageRequest(String image, boolean force) {}

    public record ContainerView(String id, String name, String image, String state, String status) {}

    public record ImageView(String id, List<String> repoTags, long sizeBytes, long createdEpochSeconds) {}

    public record NetworkView(String id, String name, String driver, String scope) {}

    public record VolumeView(String name, String driver, String mountpoint) {}
}
