package com.lightningpom.controlplane.controller;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.service.ServiceDefinition;
import com.lightningpom.core.service.ServiceDraft;
import com.lightningpom.core.service.ServiceLogTail;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.core.usecase.ClearServiceLogsUseCase;
import com.lightningpom.core.usecase.CreateServiceUseCase;
import com.lightningpom.core.usecase.DeleteServiceUseCase;
import com.lightningpom.core.usecase.GetServiceUseCase;
import com.lightningpom.core.usecase.ListServicesUseCase;
import com.lightningpom.core.usecase.ReadServiceLogsUseCase;
import com.lightningpom.core.usecase.ReadServiceRuntimeUseCase;
import com.lightningpom.core.usecase.RestartServiceUseCase;
import com.lightningpom.core.usecase.StartServiceUseCase;
import com.lightningpom.core.usecase.StopServiceUseCase;
import com.lightningpom.core.usecase.UpdateServiceUseCase;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceProbeKind;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The constant services a tenant owns (M14-3).
 *
 * <p>Eight routes: the rows and their five writes, plus the three process actions. The runtime mirror is folded
 * into the read views rather than given a route of its own - it is evidence about the same service, and an
 * operator reading a row wants "what is it doing" beside "what is it", not a second request.
 *
 * <p>A definition write is offline-tolerant by design: the row is the truth and an agent that is not connected
 * gets it on the next reconcile. The actions are not - start, stop and restart need a live machine, which is why
 * they surface {@code AGENT_UNREACHABLE} rather than recording an intent nobody carries out.
 */
@RestController
@RequestMapping("/api/v1/services")
public class ServiceController {

    private static final long DEFAULT_LOG_MAX_BYTES = 10L * 1024 * 1024;

    private static final int DEFAULT_LOG_KEEP_FILES = 5;

    private final CreateServiceUseCase create;
    private final ListServicesUseCase list;
    private final GetServiceUseCase get;
    private final ReadServiceRuntimeUseCase readRuntime;
    private final UpdateServiceUseCase update;
    private final DeleteServiceUseCase delete;
    private final StartServiceUseCase start;
    private final StopServiceUseCase stop;
    private final RestartServiceUseCase restart;
    private final ReadServiceLogsUseCase readLogs;
    private final ClearServiceLogsUseCase clearLogs;

    private final Clock clock;

    public ServiceController(
            CreateServiceUseCase create,
            ListServicesUseCase list,
            GetServiceUseCase get,
            ReadServiceRuntimeUseCase readRuntime,
            UpdateServiceUseCase update,
            DeleteServiceUseCase delete,
            StartServiceUseCase start,
            StopServiceUseCase stop,
            RestartServiceUseCase restart,
            ReadServiceLogsUseCase readLogs,
            ClearServiceLogsUseCase clearLogs,
            Clock clock) {
        this.create = create;
        this.list = list;
        this.get = get;
        this.readRuntime = readRuntime;
        this.update = update;
        this.delete = delete;
        this.start = start;
        this.stop = stop;
        this.restart = restart;
        this.readLogs = readLogs;
        this.clearLogs = clearLogs;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ConstantServiceView create(@AuthenticationPrincipal Principal caller, @RequestBody ServiceBody body) {
        return view(caller, create.create(caller, caller.tenant(), draft(body), clock.instant()));
    }

    @GetMapping
    public PageResult<ConstantServiceView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, caller.tenant(), PageRequest.of(current, size))
                .map(definition -> view(caller, definition));
    }

    @GetMapping("/{id}")
    public ConstantServiceView find(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        return view(caller, get.get(caller, caller.tenant(), Uuids.service(id)));
    }

    @PutMapping("/{id}")
    public ConstantServiceView update(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @RequestBody ServiceBody body) {
        return view(caller, update.update(caller, caller.tenant(), Uuids.service(id), draft(body), clock.instant()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "confirmName") String confirmName) {
        delete.delete(caller, caller.tenant(), Uuids.service(id), confirmName, clock.instant());
    }

    @PostMapping("/{id}/start")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void start(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        start.start(caller, caller.tenant(), Uuids.service(id), clock.instant());
    }

    @PostMapping("/{id}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        stop.stop(caller, caller.tenant(), Uuids.service(id), clock.instant());
    }

    @PostMapping("/{id}/restart")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restart(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        restart.restart(caller, caller.tenant(), Uuids.service(id), clock.instant());
    }

    /** The newest lines of one service's output; {@code tail} defaults to 200 and is bounded by the frame. */
    @GetMapping("/{id}/logs")
    public ServiceLogView logs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "tail", required = false) Integer tail) {
        UUID serviceId = Uuids.service(id);
        ServiceLogTail answer = readLogs.read(
                caller, caller.tenant(), serviceId, tail == null ? ServiceLogRequest.DEFAULT_TAIL_LINES : tail);
        return new ServiceLogView(serviceId, answer.text(), answer.truncated(), answer.lines());
    }

    /**
     * Clears one service's output. The name has to be echoed back, the same confirm the definition delete asks
     * for: wiping the only evidence of why a process failed is a destructive act, not a toggle.
     */
    @DeleteMapping("/{id}/logs")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearLogs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "confirmName") String confirmName) {
        clearLogs.clear(caller, caller.tenant(), Uuids.service(id), confirmName, clock.instant());
    }

    private ConstantServiceView view(Principal caller, ServiceDefinition definition) {
        // The runtime mirror is read in the caller's own tenant: the definition row says which tenant the
        // service belongs to, and the tenant a request may read in is the caller's, not a row's.
        ServiceRuntime runtime = readRuntime.read(caller, definition.id());
        return new ConstantServiceView(
                definition.id(),
                definition.agentId(),
                definition.name(),
                definition.runMode().name(),
                definition.mainClass(),
                definition.jvmArgs(),
                definition.args(),
                definition.command(),
                definition.scriptId(),
                definition.workingDirectory(),
                definition.environment() != null,
                definition.restartPolicy().name(),
                definition.autoStart(),
                definition.logMaxBytes(),
                definition.logKeepFiles(),
                definition.probe().kind().name(),
                definition.probe().port() == 0 ? null : definition.probe().port(),
                definition.probe().path(),
                definition.probe().intervalSeconds(),
                definition.probe().failureThreshold(),
                definition.version(),
                definition.createdBy(),
                definition.createdAt().toEpochMilli(),
                definition.updatedBy(),
                definition.updatedAt().toEpochMilli(),
                runtime == null
                        ? null
                        : new RuntimeView(
                                runtime.desiredState().name(),
                                runtime.actualState().name(),
                                runtime.pid(),
                                runtime.exitCode(),
                                runtime.restartCount(),
                                runtime.lastError(),
                                ViewTimes.epochMilli(runtime.reportedAt()),
                                runtime.definitionVersion(),
                                runtime.health().name(),
                                runtime.probeError()));
    }

    /**
     * The one body shape for create and edit. The environment is plaintext here and only here: the use case seals
     * it before a row exists, and no read view returns a value. A missing restart policy is {@code ON_FAILURE},
     * a missing log quota is the documented 10 MiB by 5, and {@code autoStart} is off unless asked for.
     */
    static ServiceDraft draft(ServiceBody body) {
        return new ServiceDraft(
                AgentId.parse(body.agentId()).value(),
                body.name(),
                runMode(body.runMode()),
                body.mainClass(),
                body.jvmArgs(),
                body.args(),
                body.command(),
                body.scriptId() == null || body.scriptId().isBlank() ? null : Uuids.service(body.scriptId()),
                body.workingDirectory(),
                body.environment() == null ? Map.of() : body.environment(),
                restartPolicy(body.restartPolicy()),
                Boolean.TRUE.equals(body.autoStart()),
                body.logMaxBytes() == null ? DEFAULT_LOG_MAX_BYTES : body.logMaxBytes(),
                body.logKeepFiles() == null ? DEFAULT_LOG_KEEP_FILES : body.logKeepFiles(),
                probe(body));
    }

    /** A missing probe is {@code NONE}; every other value is validated by the wire record itself. */
    static ServiceProbe probe(ServiceBody body) {
        ServiceProbeKind kind = probeKind(body.probeKind());
        if (kind == ServiceProbeKind.NONE) {
            return ServiceProbe.none();
        }
        if (body.probePort() == null) {
            throw new IllegalArgumentException("probePort is required for a " + kind + " probe");
        }
        int interval = body.probeIntervalSeconds() == null ? 30 : body.probeIntervalSeconds();
        int threshold = body.probeFailureThreshold() == null ? 3 : body.probeFailureThreshold();
        if (kind == ServiceProbeKind.TCP) {
            return ServiceProbe.tcp(body.probePort(), interval, threshold);
        }
        return ServiceProbe.http(body.probePort(), body.probePath(), interval, threshold);
    }

    private static ServiceProbeKind probeKind(String text) {
        if (text == null || text.isBlank()) {
            return ServiceProbeKind.NONE;
        }
        try {
            return ServiceProbeKind.valueOf(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("probeKind must be one of NONE, TCP, HTTP");
        }
    }

    private static ServiceRunMode runMode(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("runMode is required");
        }
        try {
            return ServiceRunMode.valueOf(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("runMode must be one of JAR, FILE, SCRIPT");
        }
    }

    private static ServiceRestartPolicy restartPolicy(String text) {
        if (text == null || text.isBlank()) {
            return ServiceRestartPolicy.ON_FAILURE;
        }
        try {
            return ServiceRestartPolicy.valueOf(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException("restartPolicy must be one of ON_FAILURE, ALWAYS, NEVER");
        }
    }

    public record ServiceBody(
            String agentId,
            String name,
            String runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            String scriptId,
            String workingDirectory,
            Map<String, String> environment,
            String restartPolicy,
            Boolean autoStart,
            Long logMaxBytes,
            Integer logKeepFiles,
            String probeKind,
            Integer probePort,
            String probePath,
            Integer probeIntervalSeconds,
            Integer probeFailureThreshold) {}

    public record ConstantServiceView(
            UUID id,
            UUID agentId,
            String name,
            String runMode,
            String mainClass,
            String jvmArgs,
            String args,
            String command,
            UUID scriptId,
            String workingDirectory,
            boolean hasEnvironment,
            String restartPolicy,
            boolean autoStart,
            long logMaxBytes,
            int logKeepFiles,
            String probeKind,
            Integer probePort,
            String probePath,
            int probeIntervalSeconds,
            int probeFailureThreshold,
            long version,
            String createdBy,
            long createdAtEpochMillis,
            String updatedBy,
            long updatedAtEpochMillis,
            RuntimeView runtime) {}

    public record ServiceLogView(UUID serviceId, String text, boolean truncated, int lines) {}

    public record RuntimeView(
            String desiredState,
            String actualState,
            Long pid,
            Integer exitCode,
            int restartCount,
            String lastError,
            Long reportedAtEpochMillis,
            long definitionVersion,
            String health,
            String probeError) {}
}
