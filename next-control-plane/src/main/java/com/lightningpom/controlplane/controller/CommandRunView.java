package com.lightningpom.controlplane.controller;

import com.lightningpom.core.command.CommandRun;
import com.lightningpom.core.command.CommandRunEvent;
import com.lightningpom.core.command.CommandRunSnapshot;
import java.util.List;

/**
 * One poll of a command or script run: the row as it stands now and the transitions after the caller's
 * cursor. The result fields are the command channel's digest summary; no argv or output text is carried.
 */
public record CommandRunView(
        String runId,
        String agentId,
        String commandId,
        String scriptId,
        String status,
        String failureReason,
        Integer exitCode,
        String stdoutSha256,
        int stdoutBytes,
        String stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean outputIncomplete,
        boolean environmentDropped,
        String policyId,
        String cwdRootId,
        String cwdRelative,
        List<String> envNames,
        String envSha256,
        String refusalCode,
        String refusalField,
        long createdAtEpochMillis,
        Long startedAtEpochMillis,
        Long finishedAtEpochMillis,
        List<Transition> events) {

    public static CommandRunView of(CommandRunSnapshot snapshot) {
        CommandRun run = snapshot.run();
        return new CommandRunView(
                run.id().toString(),
                run.agent().value().toString(),
                run.commandId(),
                run.scriptId() == null ? null : run.scriptId().toString(),
                run.status().name(),
                run.failureReason(),
                run.exitCode(),
                run.stdoutSha256(),
                run.stdoutBytes(),
                run.stderrSha256(),
                run.stderrBytes(),
                run.truncated(),
                run.outputIncomplete(),
                run.environmentDropped(),
                // What decided and under which directory and environment: a reader of this row can see
                // that a command ran without walking the audit trail first. Null means no proof reported.
                run.policyId(),
                run.cwdRootId(),
                run.cwdRelative(),
                run.envNames(),
                run.envSha256(),
                run.refusalCode(),
                run.refusalField(),
                run.createdAt().toEpochMilli(),
                ViewTimes.epochMilli(run.startedAt()),
                ViewTimes.epochMilli(run.finishedAt()),
                snapshot.events().stream().map(Transition::of).toList());
    }

    /** One state transition; {@code sequence} is the caller's next {@code after} value. */
    public record Transition(
            long sequence,
            String status,
            long atEpochMillis,
            Integer exitCode,
            String failureReason,
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete) {

        static Transition of(CommandRunEvent event) {
            return new Transition(
                    event.sequence(),
                    event.status().name(),
                    event.at().toEpochMilli(),
                    event.exitCode(),
                    event.failureReason(),
                    event.stdoutSha256(),
                    event.stdoutBytes(),
                    event.stderrSha256(),
                    event.stderrBytes(),
                    event.truncated(),
                    event.outputIncomplete());
        }
    }
}
