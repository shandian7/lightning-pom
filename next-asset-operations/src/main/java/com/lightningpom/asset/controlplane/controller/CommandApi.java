package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.RunningCommandStore.Running;
import com.lightningpom.platform.controlplane.controller.ViewTimes;
import java.util.List;
import java.util.Map;

/** Request and view records of the command routes, kept beside the controller rather than inside it. */
public final class CommandApi {

    private CommandApi() {}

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

    public record CommandRequest(
            List<String> argv,
            long timeoutMillis,
            Map<String, String> environment,
            String rootId,
            String relativePath,
            List<String> pathPrepend) {

        public CommandRequest(List<String> argv, long timeoutMillis, Map<String, String> environment) {
            this(argv, timeoutMillis, environment, null, null, List.of());
        }
    }
}
