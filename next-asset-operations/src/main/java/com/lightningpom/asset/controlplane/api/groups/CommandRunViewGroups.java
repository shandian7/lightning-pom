package com.lightningpom.asset.controlplane.api.groups;

import com.lightningpom.asset.controlplane.controller.CommandRunView.Transition;
import java.util.List;

public final class CommandRunViewGroups {

    private CommandRunViewGroups() {}

    public record CmdRunViewIdentity(String runId, String agentId, String commandId, String scriptId) {}

    public record CmdRunViewSummary(String status, String failureReason, Integer exitCode) {}

    public record CmdRunViewOutput(
            String stdoutSha256,
            int stdoutBytes,
            String stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean outputIncomplete) {}

    public record CmdRunViewProof(
            boolean environmentDropped,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField) {}

    public record CmdRunViewTimeline(
            long createdAtEpochMillis,
            Long startedAtEpochMillis,
            Long finishedAtEpochMillis,
            List<Transition> events) {}
}
