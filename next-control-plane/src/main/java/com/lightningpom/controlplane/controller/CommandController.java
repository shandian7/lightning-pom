package com.lightningpom.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.command.CommandRun;
import com.lightningpom.core.command.CommandRunSnapshot;
import com.lightningpom.core.command.CommandSpecFactory;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.RunningCommandStore.Running;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.AbortCommandUseCase;
import com.lightningpom.core.usecase.ListRunningCommandsUseCase;
import com.lightningpom.core.usecase.ReadFiledAbortUseCase;
import com.lightningpom.core.usecase.StartCommandRunUseCase;
import com.lightningpom.core.usecase.ViewCommandRunUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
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

/**
 * Runs one argv vector on one enrolled machine and returns what the process did.
 *
 * <p>There is no shell string anywhere in this API: {@code argv[0]} is the executable and every
 * element after it is a literal argument. LightningPom's build steps were shell scripts assembled from stored
 * strings, which made the argument surface the injection surface.
 */
@RestController
@RequestMapping("/api/v1/agents/{agentId}/commands")
public class CommandController {

    private static final long MAX_TIMEOUT_MILLIS = 600_000L;

    private final StartCommandRunUseCase startRun;
    private final ViewCommandRunUseCase viewRun;
    private final AbortCommandUseCase abortCommand;
    private final ListRunningCommandsUseCase runningCommands;
    private final ReadFiledAbortUseCase filedAborts;
    private final long heartbeatIntervalMillis;
    private final Clock clock;

    public CommandController(
            StartCommandRunUseCase startRun,
            ViewCommandRunUseCase viewRun,
            AbortCommandUseCase abortCommand,
            ListRunningCommandsUseCase runningCommands,
            ReadFiledAbortUseCase filedAborts,
            @Value("${lightningpom.agent.heartbeat-interval-millis:15000}") long heartbeatIntervalMillis,
            Clock clock) {
        this.startRun = startRun;
        this.viewRun = viewRun;
        this.abortCommand = abortCommand;
        this.runningCommands = runningCommands;
        this.filedAborts = filedAborts;
        this.heartbeatIntervalMillis = heartbeatIntervalMillis;
        this.clock = clock;
    }

    /**
     * Starts one command. The answer is 202 with the run id, not the outcome: a command may run for ten
     * minutes, and the request is milliseconds. Poll {@code GET .../runs/{runId}} with the last sequence
     * seen as {@code after}; a timeout is a terminal state and a lost result is a failed run.
     */
    @PostMapping
    public ResponseEntity<CommandRunAccepted> dispatch(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @RequestBody CommandRequest body) {
        if (body.timeoutMillis() <= 0 || body.timeoutMillis() > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between 1 and " + MAX_TIMEOUT_MILLIS);
        }

        boolean rooted = body.rootId() != null && !body.rootId().isBlank();
        if (rooted
                && body.workingDirectory() != null
                && !body.workingDirectory().isBlank()) {
            throw new IllegalArgumentException(
                    "supply either rootId + relativePath or workingDirectory, not both: the agent cannot"
                            + " resolve a root id and an absolute path at the same time");
        }
        if (rooted) {
            CommandSpecFactory.Prepared prepared = CommandSpecFactory.buildV2(
                    caller,
                    body.argv(),
                    body.rootId(),
                    body.relativePath() == null || body.relativePath().isBlank() ? "." : body.relativePath(),
                    body.environment(),
                    body.pathPrepend(),
                    body.timeoutMillis(),
                    caller.tenant());
            CommandRun run = startRun.startV2(
                    caller,
                    caller.tenant(),
                    AgentId.parse(agentId),
                    prepared.spec(),
                    prepared.environmentDropped(),
                    clock.instant());
            return ResponseEntity.accepted().body(new CommandRunAccepted(run.id()));
        }

        CommandSpecFactory.Prepared prepared = CommandSpecFactory.build(
                caller,
                body.argv(),
                body.workingDirectory(),
                body.environment(),
                body.timeoutMillis(),
                caller.tenant());
        CommandRun run = startRun.start(
                caller,
                caller.tenant(),
                AgentId.parse(agentId),
                prepared.command(),
                prepared.environmentDropped(),
                clock.instant());
        return ResponseEntity.accepted().body(new CommandRunAccepted(run.id()));
    }

    /**
     * One poll of a command run. The row is the answer; the events are the transitions after the caller's
     * last sequence. A run id that belongs to another machine is a 404, not an empty snapshot.
     */
    @GetMapping("/runs/{runId}")
    public CommandRunView view(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String runId,
            @RequestParam(defaultValue = "0") long after,
            @RequestParam(defaultValue = "100") int limit) {
        CommandRunSnapshot snapshot =
                viewRun.view(caller, caller.tenant(), AgentId.parse(agentId), Uuids.commandRun(runId), after, limit);
        return CommandRunView.of(snapshot);
    }

    /**
     * What this tenant's machine says it is running right now. An empty list means the mirror has nothing
     * for it, and {@code runningCommandsAdvertised} says which of the two reasons that is: a machine that
     * promised the report and is idle, or a machine that never promised one. The flag is the persisted
     * advertisement, so an instance that does not hold the socket can still answer.
     *
     * <p>No argv, by decision: the list is readable by a monitoring account, and its only job is to name
     * the ids an operator may stop.
     *
     * <p>The wrapper carries the server's own observation instant, taken before the read, and the heartbeat
     * interval the deployment uses. Together they let a caller say how old an empty list may be without
     * guessing a number: the mirror is at most one beat behind. The instant is about this read, not about a
     * row - a row's {@code reportedAt} is when a machine spoke, which is a different question, and an empty
     * list has no row to carry it.
     */
    @GetMapping
    public RunningCommandsView running(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @RequestParam(name = "limit", defaultValue = "50") int limit) {
        Instant observedAt = clock.instant();
        ListRunningCommandsUseCase.Mirror mirror =
                runningCommands.list(caller, caller.tenant(), AgentId.parse(agentId), limit);
        List<RunningCommandView> commands =
                mirror.commands().stream().map(RunningCommandView::of).toList();
        return new RunningCommandsView(
                observedAt.toEpochMilli(), heartbeatIntervalMillis, mirror.runningCommandsAdvertised(), commands);
    }

    public record RunningCommandsView(
            long observedAtEpochMillis,
            long heartbeatIntervalMillis,
            boolean runningCommandsAdvertised,
            List<RunningCommandView> commands) {}

    public record RunningCommandView(
            String commandId, String agentId, long firstReportedAtEpochMillis, long reportedAtEpochMillis) {

        static RunningCommandView of(Running row) {
            return new RunningCommandView(
                    row.commandId(),
                    row.agent().toString(),
                    row.firstReportedAt().toEpochMilli(),
                    row.reportedAt().toEpochMilli());
        }
    }

    /**
     * Asks that one command be stopped. 202 rather than 200 for the same reason a transfer cancel is 202: the
     * answer is about an instruction, not about a process that has already gone. Since {@code T104} the body says
     * which of the two it is - {@code aborting} when this instance holds the session and sent the frame,
     * {@code recorded} when the instruction is filed and a future heartbeat of that machine is what will deliver
     * it. An id this instance is not driving stopped being a 409 for exactly that reason: there is now a row to
     * leave the request on.
     */
    @PostMapping("/{commandId}/abort")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AbortView abort(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String agentId,
            @PathVariable String commandId,
            @RequestParam(name = "reason", defaultValue = "") String reason) {
        CommandGateway.AbortOutcome outcome =
                abortCommand.abort(caller, caller.tenant(), AgentId.parse(agentId), commandId, reason, clock.instant());
        if (outcome == CommandGateway.AbortOutcome.FILED) {
            return new AbortView(
                    commandId,
                    "recorded",
                    "nothing is awaiting that command here, so the instruction"
                            + " is filed for the instance holding this machine's session; it goes out on that machine's"
                            + " next heartbeat, and this answer does not claim it has");
        }
        return new AbortView(
                commandId,
                "aborting",
                "the machine has been told to stop; the command's own result"
                        + " carries a null exit code and is written by the thread that dispatched it");
    }

    /**
     * What became of the instruction filed for one command. A 202 {@code recorded} answer says the request was
     * filed, not that it reached the machine; this is the read that lets an operator ask again, and it now
     * separates the three outcomes instead of answering "not pending" for all of them: {@code PENDING} is
     * still waiting for the instance that holds the session, {@code DELIVERED} means a driver sent the frame,
     * {@code EXPIRED} means nobody did inside the window. {@code ABSENT} is a command with no row - never
     * filed, or filed so long ago that its trace was collected. It does not return the filed reason, which is
     * free-form operator text.
     *
     * <p>An absent instruction is a 200 with {@code state=ABSENT}, not a 404, so this route cannot be used
     * to probe for an id that belongs to another agent or another tenant.
     *
     * <p>{@code stateAt} is when the row entered its current state, so for a delivered stop it is the delivery
     * time. {@code expiresAt} is the end of the window the filing had, which for a terminal row is history
     * rather than a deadline.
     */
    @GetMapping("/{commandId}/instruction")
    public FiledInstructionView instruction(
            @AuthenticationPrincipal Principal caller, @PathVariable String agentId, @PathVariable String commandId) {
        return filedAborts
                .read(caller, caller.tenant(), AgentId.parse(agentId), commandId)
                .map(FiledInstructionView::of)
                .orElseGet(() -> FiledInstructionView.absent(commandId));
    }

    public record FiledInstructionView(
            String commandId,
            String state,
            Long requestedAtEpochMillis,
            Long expiresAtEpochMillis,
            Long stateAtEpochMillis) {

        static FiledInstructionView of(CommandAbortStore.Instruction filed) {
            return new FiledInstructionView(
                    filed.commandId(),
                    filed.state().name(),
                    ViewTimes.epochMilli(filed.requestedAt()),
                    ViewTimes.epochMilli(
                            filed.requestedAt() == null
                                    ? null
                                    : filed.requestedAt().plus(CommandAbortStore.INSTRUCTION_KEEP)),
                    ViewTimes.epochMilli(filed.stateAt()));
        }

        static FiledInstructionView absent(String commandId) {
            return new FiledInstructionView(commandId, "ABSENT", null, null, null);
        }
    }

    public record AbortView(String commandId, String outcome, String detail) {}

    /**
     * A command request. The legacy shape names an absolute {@code workingDirectory}; the rooted shape names
     * {@code rootId} and an optional {@code relativePath}, which only the target machine can turn into a path.
     * Supplying both shapes is refused rather than silently preferring one.
     */
    public record CommandRequest(
            List<String> argv,
            String workingDirectory,
            long timeoutMillis,
            Map<String, String> environment,
            String rootId,
            String relativePath,
            List<String> pathPrepend) {

        public CommandRequest(
                List<String> argv, String workingDirectory, long timeoutMillis, Map<String, String> environment) {
            this(argv, workingDirectory, timeoutMillis, environment, null, null, List.of());
        }
    }
}
