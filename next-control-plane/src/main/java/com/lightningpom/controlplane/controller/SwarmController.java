package com.lightningpom.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ChangeSwarmClusterUseCase;
import com.lightningpom.core.usecase.ChangeSwarmServiceUseCase;
import com.lightningpom.core.usecase.ListSwarmNodesUseCase;
import com.lightningpom.core.usecase.ListSwarmServicesUseCase;
import com.lightningpom.core.usecase.ListSwarmTasksUseCase;
import com.lightningpom.core.usecase.OpenSwarmLogsUseCase;
import com.lightningpom.core.usecase.UpsertSwarmServiceUseCase;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmLogTarget;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceAction;
import com.lightningpom.protocol.SwarmServiceSpec;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;

/**
 * The Swarm cluster behind one machine, as that machine's engine describes it.
 *
 * <p>Three list GETs are one path per list, the same shape the Docker lists use: a caller that asked for nodes
 * should not have to read a discriminator to know what came back.
 *
 * <p>The cluster belongs to the manager, so a machine that is not one answers with a refusal that says so -
 * the platform keeps no copy of the cluster and cannot know before asking. That refusal has its own status
 * and its own code, because the operator's next step is to pick the manager rather than to retry here.
 *
 * <p>The body keeps the array shape every client already reads; the fact that the machine stopped early
 * travels in a header, because a truncated list that looked complete would be a lie the UI cannot detect.
 *
 * <p>Reads are not audited: nothing here changes a machine.
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/docker/swarm")
public class SwarmController {

    /** The same header the Docker lists use: a list that stopped early must say so. */
    public static final String TRUNCATED_HEADER = "X-LightningPom-Truncated";

    private final ListSwarmNodesUseCase nodes;
    private final ListSwarmServicesUseCase services;
    private final ListSwarmTasksUseCase tasks;
    private final ChangeSwarmServiceUseCase change;
    private final UpsertSwarmServiceUseCase upsert;
    private final ChangeSwarmClusterUseCase cluster;
    private final OpenSwarmLogsUseCase logs;

    private final Clock clock;

    public SwarmController(
            ListSwarmNodesUseCase nodes,
            ListSwarmServicesUseCase services,
            ListSwarmTasksUseCase tasks,
            ChangeSwarmServiceUseCase change,
            UpsertSwarmServiceUseCase upsert,
            ChangeSwarmClusterUseCase cluster,
            OpenSwarmLogsUseCase logs,
            Clock clock) {
        this.nodes = nodes;
        this.services = services;
        this.tasks = tasks;
        this.change = change;
        this.upsert = upsert;
        this.cluster = cluster;
        this.logs = logs;
        this.clock = clock;
    }

    @GetMapping("/nodes")
    public ResponseEntity<List<NodeView>> nodes(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<SwarmNodesResult.Node> listing = nodes.list(caller, caller.tenant(), AgentId.parse(agentId));
        return listing(
                listing,
                listing.items().stream()
                        .map(row -> new NodeView(
                                row.id(), row.name(), row.address(), row.state(), row.role(), row.availability()))
                        .toList());
    }

    @GetMapping("/services")
    public ResponseEntity<List<ServiceView>> services(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<SwarmServicesResult.Service> listing =
                services.list(caller, caller.tenant(), AgentId.parse(agentId));
        return listing(
                listing,
                listing.items().stream()
                        .map(row -> new ServiceView(
                                row.id(),
                                row.name(),
                                row.image(),
                                row.mode(),
                                row.replicas(),
                                row.spec(),
                                row.version()))
                        .toList());
    }

    @GetMapping("/tasks")
    public ResponseEntity<List<TaskView>> tasks(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId) {
        DockerListing<SwarmTasksResult.Task> listing = tasks.list(caller, caller.tenant(), AgentId.parse(agentId));
        return listing(
                listing,
                listing.items().stream()
                        .map(row -> new TaskView(
                                row.id(), row.name(), row.serviceId(), row.nodeId(), row.desiredState(), row.state()))
                        .toList());
    }

    /**
     * Removes one service. The body's {@code confirmName} must equal the service's name as the engine reports
     * it: a direct API caller who skipped the console still has to name the service they mean to delete.
     */
    @PostMapping("/services/{serviceId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestBody RemoveRequest body) {
        change.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.REMOVE,
                serviceId,
                body.confirmName(),
                null,
                0L,
                clock.instant());
    }

    /**
     * Replaces the image one service runs. {@code version} is the engine version the service was read at; the
     * engine refuses the change if somebody edited it in between.
     */
    @PostMapping("/services/{serviceId}/image")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateImage(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestBody ImageRequest body) {
        change.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.IMAGE_UPDATE,
                serviceId,
                null,
                body.image(),
                body.version(),
                clock.instant());
    }

    /**
     * Creates a whole service from the spec. The engine assigns the id; the answer carries it so the caller can
     * read the new service back. There is no confirm echo here: creating a service is not destructive to an
     * existing object, and the two-level action already gates who may do it.
     */
    @PostMapping("/services")
    public ResponseEntity<ServiceUpsertedView> create(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody UpsertRequest body) {
        String id =
                upsert.upsert(caller, caller.tenant(), AgentId.parse(agentId), body.spec(), null, 0L, clock.instant());
        return ResponseEntity.status(HttpStatus.CREATED).body(new ServiceUpsertedView(id, true));
    }

    /**
     * Rewrites a whole service at the engine version it was read at. A concurrent edit makes the engine refuse
     * with {@code SWARM_REJECTED} rather than silently overwriting it.
     */
    @PutMapping("/services/{serviceId}")
    public ResponseEntity<ServiceUpsertedView> update(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestBody UpsertRequest body) {
        String id = upsert.upsert(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                body.spec(),
                serviceId,
                body.version(),
                clock.instant());
        return ResponseEntity.ok(new ServiceUpsertedView(id, false));
    }

    /**
     * Turns this machine into the first manager of a new cluster. {@code confirmInit} must be true: creating a
     * cluster on a machine is a lifecycle change, not a side effect of an ordinary request. The operator's
     * confirmation is checked here and again by the wire record, not against a name the platform would have to
     * invent - there is no cluster yet to echo.
     */
    @PostMapping("/init")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void init(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody InitRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.INIT,
                SwarmClusterActionArgs.init(body.listenAddr(), body.advertiseAddr(), body.force(), body.confirmInit()),
                clock.instant());
    }

    /**
     * Joins this machine to an existing cluster. The token is a credential: it travels to the engine and never
     * into the chain. {@code confirmJoin} must be true because joining changes who this machine belongs to.
     */
    @PostMapping("/join")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void join(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody JoinRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.JOIN,
                SwarmClusterActionArgs.join(
                        body.remoteAddrs(),
                        body.joinToken(),
                        body.listenAddr(),
                        body.advertiseAddr(),
                        body.confirmJoin()),
                clock.instant());
    }

    /**
     * Makes this machine leave its cluster. {@code confirmSwarmId} must equal the engine's current swarm id and
     * {@code force} must be explicit; both are checked by the agent next to the engine.
     */
    @PostMapping("/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody LeaveRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.LEAVE,
                SwarmClusterActionArgs.leave(body.confirmSwarmId(), body.force()),
                clock.instant());
    }

    /** Removes one node. The echo names the node the operator means to take out. */
    @PostMapping("/nodes/{nodeId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeNode(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String nodeId,
            @RequestBody NodeRemoveRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.REMOVE_NODE,
                SwarmClusterActionArgs.removeNode(nodeId, body.confirmNodeId()),
                clock.instant());
    }

    /**
     * Changes one node's availability or role. No echo here: the node id is the address of the change, and the
     * engine refuses an id it does not hold.
     */
    @PutMapping("/nodes/{nodeId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateNode(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String nodeId,
            @RequestBody NodeUpdateRequest body) {
        cluster.change(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                SwarmServiceAction.UPDATE_NODE,
                SwarmClusterActionArgs.updateNode(nodeId, body.availability(), body.role()),
                clock.instant());
    }

    /**
     * Follows one service's log. The body is the same NDJSON the container log route writes - one
     * {@code {"text":"..."}} per chunk, then exactly one {@code {"closed":...}} or {@code {"failed":...}} - because
     * an operator watching a workload's output should not have to learn a second stream protocol. The use case
     * runs on the request thread, so a bad tail, a caller without {@code READ_DOCKER} or a machine that cannot
     * serve Swarm is refused with a status before the first byte; failures after that are events in the body.
     *
     * <p>This is a read: {@code READ_DOCKER}, no audit event.
     */
    @GetMapping(value = "/services/{serviceId}/logs", produces = DockerController.LOGS_MEDIA_TYPE)
    public ResponseBodyEmitter serviceLogs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String serviceId,
            @RequestParam(defaultValue = "200") int tail,
            @RequestParam(defaultValue = "false") boolean follow,
            HttpServletResponse response) {
        return logs(caller, agentId, SwarmLogTarget.SERVICE, serviceId, tail, follow, response);
    }

    /** The task sibling of {@link #serviceLogs}: one replica's own output instead of the service's fan-out. */
    @GetMapping(value = "/tasks/{taskId}/logs", produces = DockerController.LOGS_MEDIA_TYPE)
    public ResponseBodyEmitter taskLogs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String taskId,
            @RequestParam(defaultValue = "200") int tail,
            @RequestParam(defaultValue = "false") boolean follow,
            HttpServletResponse response) {
        return logs(caller, agentId, SwarmLogTarget.TASK, taskId, tail, follow, response);
    }

    private ResponseBodyEmitter logs(
            Principal caller,
            String agentId,
            SwarmLogTarget target,
            String targetId,
            int tail,
            boolean follow,
            HttpServletResponse response) {
        DockerLogStreamPump pump = new DockerLogStreamPump();
        DockerLogStream opened =
                logs.open(caller, caller.tenant(), AgentId.parse(agentId), target, targetId, tail, follow, pump);
        pump.attach(opened);

        ResponseBodyEmitter emitter = new ResponseBodyEmitter(-1L);
        emitter.onCompletion(pump::cancel);
        emitter.onError(failure -> pump.cancel());
        emitter.onTimeout(pump::cancel);

        return DockerController.logEmitter(pump, response, emitter);
    }

    private static <T> ResponseEntity<List<T>> listing(DockerListing<?> listing, List<T> body) {
        return ResponseEntity.ok()
                .header(TRUNCATED_HEADER, Boolean.toString(listing.truncated()))
                .body(body);
    }

    public record NodeView(String id, String name, String address, String state, String role, String availability) {}

    /**
     * The row an operator reads, plus the whole spec and engine version so the edit drawer can change one
     * service without dropping the field groups it does not show. Both trailing fields are null from an agent
     * that predates the readback.
     */
    public record ServiceView(
            String id, String name, String image, String mode, int replicas, SwarmServiceSpec spec, Long version) {}

    public record TaskView(
            String id, String name, String serviceId, String nodeId, String desiredState, String state) {}

    /** The removal echo: the operator names the service they are about to delete. */
    public record RemoveRequest(String confirmName) {}

    /** The new image and the engine version it was chosen against. */
    public record ImageRequest(String image, long version) {}

    /**
     * The whole spec for a create or rewrite. {@code version} is ignored on create and required on update; the
     * spec record itself validates every field group before the frame is sent.
     */
    public record UpsertRequest(long version, SwarmServiceSpec spec) {}

    /** The id the engine now owns, and whether this was a create. */
    public record ServiceUpsertedView(String id, boolean created) {}

    /** Initialising a cluster needs an explicit acknowledgement; the addresses are optional engine hints. */
    public record InitRequest(Boolean confirmInit, String listenAddr, String advertiseAddr, Boolean force) {}

    /** Joining needs the token and at least one manager address, plus an explicit acknowledgement. */
    public record JoinRequest(
            Boolean confirmJoin, List<String> remoteAddrs, String joinToken, String listenAddr, String advertiseAddr) {}

    /** Leaving needs the swarm-id echo and an explicit force flag. */
    public record LeaveRequest(String confirmSwarmId, Boolean force) {}

    /** Removing a node needs the operator's echo of the node id. */
    public record NodeRemoveRequest(String confirmNodeId) {}

    /** A node update names availability, role, or both; the wire record refuses an empty change. */
    public record NodeUpdateRequest(String availability, String role) {}
}
