package com.lightningpom.pipeline.client;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.port.CommandOutputSink;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Running a stored script on a machine.
 *
 * <p>The script library and the command channel both belong to the asset-operations service, so running a
 * script is that service's work and this port is the pipeline service's way of asking for it.
 *
 * <p>The three entries are three different questions, not three versions of one: {@code run} waits for the
 * machine and answers with the history row and the command result, {@code start} writes the row and answers
 * at once, and {@code startTracked} answers with both persistent identities so an orchestrator can link the
 * run to its stage and cancel it later.
 */
public interface RunScriptUseCase {

    /**
     * Runs the script and waits for it.
     *
     * @param secretRefs placeholder name to asset id; the credential of each asset supplies the value
     * @param timeoutMillis null means the service's own default ceiling
     */
    ScriptRunOutcome run(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now);

    /** Starts the script without waiting for it; the run row is written before this answers. */
    CommandRun start(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Instant now);

    /** Starts the script and answers with both identities, so the caller can link and cancel it. */
    AsyncScriptRun startTracked(
            Principal caller,
            UUID scriptId,
            AgentId agentId,
            Map<String, String> variables,
            Map<String, String> secretRefs,
            Long timeoutMillis,
            Map<String, String> environment,
            Instant now,
            Runnable onTerminal,
            CommandOutputSink outputSink);

    /** The two persistent identities one tracked start produced. */
    record AsyncScriptRun(UUID scriptRunId, CommandRun commandRun) {}
}
