package com.lightningpom.arch;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Every refusal the production code constructs either has a handler at the HTTP boundary or is listed here with
 * the reason it never gets there.
 *
 * <p>{@code T16} found two types that were constructed, named and documented - and answered with Spring's
 * default 500, because nothing registered a handler and no registered type was a supertype. Nobody had asked
 * the question at all: the advice had grown one handler per refusal as each slice needed one, which is fine as
 * a way to write code and a poor way to notice the two you did not write.
 *
 * <p>Both directions are asserted, for the reason every other inventory here asserts both. A type constructed
 * and unlisted fails, and a listed type that later gains a handler fails too, because the note claiming it
 * cannot reach HTTP has become the lie.
 *
 * <p>A handler counts for its subtypes, the way Spring resolves one: {@code AgentUnreachableException} covers
 * anything beneath it, so a supertype registration is a real answer, not an accident.
 */
class RefusalCoverageInventoryTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(new ImportOption.DoNotIncludeTests())
            .withImportOption(new ImportOption.DoNotIncludePackageInfos())
            .importPackages("com.lightningpom");

    /**
     * Constructed in production, reaches the caller as a protocol result or an agent-side refusal instead of an
     * HTTP answer. Each entry says which boundary it dies at.
     */
    private static final Map<String, String> NEVER_HTTP = new HashMap<>(Map.of(
            "BuildFailedException",
                    "the runner's own build terminal (SystemGitBuildDaemon). AgentBuildWorker catches it and"
                            + " answers the wire as BUILD_END(failed=<reason>) - the operator reads a platform"
                            + " code, not an HTTP status. The type never leaves the runner JVM, so no HTTP"
                            + " handler could name it.",
            "ReleaseFailure",
                    "the release orchestration's own unwind (BuildReleaseRunner.ship). It carries the platform"
                            + " code the release row will record - RUNNER_LOST, MANIFEST_MISSING, PUSH_FAILED and"
                            + " the rest - is caught in the same method, and never leaves that thread: the"
                            + " operator reads the row's failureReason through the release poll route, not an HTTP"
                            + " status. The return 202 has already been sent before the work starts.",
            "AgentDockerWorker$StdinBudgetExhaustedException",
                    "the agent's own stdin-budget terminal (AgentDockerWorker.inputExec). It is "
                            + "typed so the worker's dockerFailure answers the wire as STDIN_BUDGET on a "
                            + "DOCKER_FAILED frame - the operator reads capacity, not an engine failure. The "
                            + "type never leaves the agent JVM, so no HTTP status could name it.",
            "InvalidFrameException",
                    "the transport's own refusal. Thrown by the codec (FrameCodec) and caught on "
                            + "both ends where the bytes arrive (AgentSessionHandler, AgentSession, AgentSessionClient), "
                            + "which turn it into a protocol error frame plus a closed or ignored session. There is no "
                            + "request in flight for an HTTP status to answer.",
            "FileRejectedException",
                    "the agent's file-admission refusal (FileRoots, PullSource, FilePushReceiver, "
                            + "PartialTransfer). It is caught on the agent and crosses the socket as an ErrorCode on a "
                            + "FileFinished/error frame; on the platform side the same fact arrives as "
                            + "FileTransferRejectedException, which does have a handler and decides the status from the "
                            + "code - so adding a handler for this type would map a refusal the platform never holds.",
            "CommandExecutionException",
                    "thrown on the agent when a process cannot be started or the wait for it "
                            + "is interrupted (CommandRunner.java:91 and :140). The agent's session client catches "
                            + "RuntimeException around that path and reports the failure back as a command result, so the "
                            + "type never exists on the platform side and no HTTP status could name it.",
            "DockerUnavailableException",
                    "the agent's answer to 'no local engine' (LocalDockerDaemon). It is "
                            + "caught by AgentDaemon's startup probe and becomes the absence of the docker capability, "
                            + "not a request failure: the control plane cannot send a docker request to an agent that did "
                            + "not advertise one. When M6-1 gives the control plane a docker read face, the failure of a "
                            + "request that was sent will need its own platform-side type and status - that is a new "
                            + "decision, not a handler for this agent-local one.",
            "CommandTimedOutException",
                    "the dispatch deadline inside the run worker, not a request thread. WebSocketCommandGateway "
                            + "throws it when the result frame does not arrive before timeout + slack; "
                            + "StartCommandRunUseCase and RunScriptUseCase catch it on the background thread they "
                            + "submit (StartCommandRunUseCase.start's executor.submit, RunScriptUseCase.start's "
                            + "commandRunExecutor.submit) and write the terminal run row TIMED_OUT. The 202 has "
                            + "already been sent, so there is no HTTP request left for a status to answer - the "
                            + "operator reads the run poll.",
            "CommandResultLostException",
                    "the heartbeat's own verdict that the machine is alive and no longer running this command. "
                            + "WebSocketCommandGateway rethrows it after the session's reconcile, and the same two "
                            + "run workers catch it on their background thread, writing the terminal row FAILED with "
                            + "failureReason RESULT_LOST. Like its timeout sibling, the 202 is already sent and the "
                            + "caller polls the run row, so no HTTP status could name it.",
            "DockerSwarmException",
                    "the agent's own Swarm refusal (LocalDockerDaemon.readingSwarm): this machine is not a Swarm "
                            + "manager, has not joined a swarm, or its engine could not be reached. "
                            + "AgentSwarmWorker catches it and answers the wire as "
                            + "DOCKER_FAILED(reason=SWARM_UNAVAILABLE|SWARM_REJECTED) - the operator reads the "
                            + "platform's own code, not an HTTP status. The type never leaves the agent JVM, and "
                            + "the platform's two answers for it are DockerRejectedException's reasons, which do "
                            + "have a handler."));

    static {
        NEVER_HTTP.put(
                "UnknownFrameTypeException",
                "the append-only half of the codec's refusal: FrameCodec names a type code this build does"
                        + " not know, and AgentSessionHandler skips that one frame instead of closing the"
                        + " session. It never reaches HTTP because there is no request behind a frame a peer"
                        + " sent to a socket.");
        NEVER_HTTP.put(
                "FileAbsentException",
                "the agent's own 'nothing at that path' (FileRoots). FilePullServing and FileDeleteServing"
                        + " catch it and answer the wire with ErrorCode.NO_SUCH_FILE; a control-plane caller"
                        + " reads that code, and the exception never crosses the HTTP boundary.");
        NEVER_HTTP.put(
                "PipelineExecutor$UpstreamNotBuiltException",
                "the pipeline executor's own refusal when a RELEASE stage names an upstream BUILD stage that did"
                        + " not produce a build (PipelineExecutor.resolve). It is caught in the same method,"
                        + " turned into a stage failure carrying the code UPSTREAM_NOT_BUILT and recorded on the"
                        + " stage run, and never leaves the executor thread - the operator reads the stage's"
                        + " errorCode, not an HTTP status.");
        NEVER_HTTP.put(
                "PipelineExecutor$ReferenceGoneException",
                "the graph executor's internal marker for a stage reference that disappeared. Graph admission,"
                        + " creation and retry catch it in the same executor pass and write FAILED/REFERENCE_GONE"
                        + " to the stage row; it never leaves the background executor for an HTTP handler.");
        NEVER_HTTP.put(
                "ReleaseChannelException",
                "the release source's own transport failure (GiteeReleaseChannel / ReleaseFetcher). The"
                        + " update check catches it and answers UNKNOWN - never 'up to date' - and the"
                        + " executor catches it and fails the job; neither turns it into an HTTP status, so"
                        + " no handler could name it.");
        NEVER_HTTP.put(
                "CommandRejectedException",
                "the deny policy's refusal (DispatchCommandUseCase). The HTTP 202 was sent before the command"
                        + " ran on a background thread; the exception dies there and becomes the run's"
                        + " failureReason plus a command.rejected audit row, so the operator reads the poll"
                        + " route, not an HTTP status. It never reaches a request.");
        NEVER_HTTP.put(
                "CommandRefusedException",
                "the agent's own execution refusal (ExecutionPolicy). It never reaches an HTTP handler: the"
                        + " agent refuses to spawn the command at all, and the refusal is the command's own"
                        + " terminal state rather than an answer to a request that is in flight. It is named"
                        + " here rather than left out because a refusal nobody can see is indistinguishable"
                        + " from a command that hung.");
        NEVER_HTTP.put(
                "TenantStatusUnavailableException",
                "the terminal supervisor's transient store failure (JdbcTenantStore.statusOf)."
                        + " TenantStore.isSuspendedSafely catches it inside the already-open WebSocket session,"
                        + " reports it through the caller's warning callback and keeps that session alive; no HTTP"
                        + " request is in flight for an exception handler to answer.");
        NEVER_HTTP.put(
                "AiChatStreamService$StreamDisconnected",
                "the SSE writer's own 'the browser stopped reading' marker. AiChatStreamService.executeChat catches it in the"
                        + " virtual thread that streams the answer and completes the emitter locally; the HTTP"
                        + " response is already committed as an event stream, so there is no status left to"
                        + " change and no handler that could name the type.");
        NEVER_HTTP.put(
                "AiStreamCancelledException",
                "the tool chat's own cancellation marker (ChatRunContext.cancel). AiToolChatService checks the"
                        + " context between rounds and the model client stops its upstream stream through the"
                        + " registered handle; AiChatStreamService completes the emitter without an error event, so no"
                        + " HTTP boundary ever sees the type.");
        NEVER_HTTP.put(
                "ResponseTooLargeException",
                "the bounded response stream's internal marker (BoundedInputStream), converted where it is"
                        + " thrown into McpTransportException(RESPONSE_TOO_LARGE); McpExceptionHandler names that"
                        + " category, and the package-private marker itself never leaves the transport layer to"
                        + " reach an HTTP handler.");
    }

    /** Floors for the measuring instrument. */
    private static final int EXCEPTION_TYPES_FLOOR = 10;

    private static final int HANDLERS_FLOOR = 8;

    @Test
    void everyConstructedRefusalHasAHandlerOrAReason() {
        Set<String> handled = handledTypes();
        List<String> unhandled = new ArrayList<>();
        for (String type : constructedExceptions()) {
            if (coveredBy(type, handled) || NEVER_HTTP.containsKey(shortName(type))) {
                continue;
            }
            unhandled.add(type);
        }
        assertTrue(
                unhandled.isEmpty(),
                "these refusal types are built by the production code but nothing at the"
                        + " HTTP boundary names them, so a caller reads them as a server error: " + unhandled
                        + "\neither register an @ExceptionHandler that says what the caller should do next, or add the"
                        + " type to NEVER_HTTP naming the boundary it dies at");
    }

    @Test
    void listedNonHttpRefusalsStillHaveNoHandler() {
        Set<String> handled = handledTypes();
        List<String> nowCovered = new ArrayList<>();
        for (String listed : NEVER_HTTP.keySet()) {
            for (String type : constructedExceptions()) {
                if (shortName(type).equals(listed) && coveredBy(type, handled)) {
                    nowCovered.add(listed + " is now answered by a handler, so the note is stale");
                }
            }
        }
        assertTrue(
                nowCovered.isEmpty(),
                "these refusals are listed as never reaching HTTP, yet the boundary" + " answers them today: "
                        + nowCovered);
    }

    @Test
    void theScanSeesBothSidesOfTheBoundary() {
        Set<String> types = constructedExceptions();
        Set<String> handlers = handledTypes();
        System.out.println("[T17-refusals] exceptionTypes=" + types.size() + " handlers=" + handlers.size()
                + " nonHttp=" + NEVER_HTTP.size() + " types="
                + new TreeSet<>(types.stream()
                        .map(RefusalCoverageInventoryTest::shortName)
                        .toList()));
        assertTrue(
                types.size() >= EXCEPTION_TYPES_FLOOR,
                "the scan found " + types.size()
                        + " refusal types constructed in production, below the floor of " + EXCEPTION_TYPES_FLOOR
                        + " - the scan is broken, the boundary is not");
        assertTrue(
                handlers.size() >= HANDLERS_FLOOR,
                "the scan read " + handlers.size()
                        + " handler types off the advice, below the floor of " + HANDLERS_FLOOR
                        + "; if that number is 0 the annotation is not being read and every type above would look unhandled");
    }

    /** full class names of exception types the production code constructs. */
    private static Set<String> constructedExceptions() {
        Set<String> out = new LinkedHashSet<>();
        for (JavaClass clazz : CLASSES) {
            if (!isThrowable(clazz)) {
                continue;
            }
            for (JavaClass caller : CLASSES) {
                boolean built = caller.getConstructorCallsFromSelf().stream()
                        .map(JavaCall::getTargetOwner)
                        .anyMatch(owner -> owner.equals(clazz));
                if (built) {
                    out.add(clazz.getName());
                    break;
                }
            }
        }
        return out;
    }

    /** every type some {@code @ControllerAdvice} registers a handler for. */
    private static Set<String> handledTypes() {
        Set<String> out = new LinkedHashSet<>();
        for (JavaClass clazz : CLASSES) {
            // The advice in this project is a @RestControllerAdvice, which is @ControllerAdvice by
            // meta-annotation, so the presence test has to go through Spring's merged lookup: checking the
            // annotation name directly reads zero handlers and would then call every refusal unhandled.
            Class<?> advice = load(clazz.getName());
            if (advice == null || AnnotatedElementUtils.findMergedAnnotation(advice, ControllerAdvice.class) == null) {
                continue;
            }
            for (Method method : advice.getDeclaredMethods()) {
                Annotation declared = AnnotatedElementUtils.findMergedAnnotation(method, ExceptionHandler.class);
                if (declared == null) {
                    continue;
                }
                for (Class<?> value : ((ExceptionHandler) declared).value()) {
                    // The catch-all net (Exception/Throwable) is the "one error shape" guarantee for bugs,
                    // not a refusal mapping: counting it would answer every type by assignability and make
                    // both directions above vacuous. A refusal still needs a handler that names it.
                    if (value == Exception.class || value == Throwable.class) {
                        continue;
                    }
                    out.add(value.getName());
                }
            }
        }
        return out;
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException | NoClassDefFoundError _) {
            return null;
        }
    }

    /** Spring resolves a handler by assignability, so a registered supertype answers for what it covers. */
    private static boolean coveredBy(String type, Set<String> handled) {
        Class<?> clazz = load(type);
        if (clazz == null) {
            return false;
        }
        for (String candidate : handled) {
            Class<?> handler = load(candidate);
            if (handler != null && handler.isAssignableFrom(clazz)) {
                return true;
            }
        }
        return false;
    }

    /** ArchUnit knows the bytecode hierarchy, so this is one question rather than a walk. */
    private static boolean isThrowable(JavaClass clazz) {
        return clazz.isAssignableTo(Throwable.class);
    }

    private static String shortName(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return fullName.substring(lastDot + 1);
    }
}
