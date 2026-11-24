package com.lightningpom.core.alert;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceHealth;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The one judgment every caller shares: preview, evaluator, and whatever reads a rule next. It is pure - the
 * snapshot is already in memory, and no method here writes, authenticates or audits.
 *
 * <p>UNKNOWN is not FALSE. It means the bounded read behind the snapshot could not see far enough to answer,
 * so the state machine must not resolve a firing alert from it.
 */
public final class AlertPredicates {

    public enum Verdict {
        TRUE,
        FALSE,
        UNKNOWN
    }

    public record Candidate(String targetKey, String value, String threshold, Verdict verdict) {}

    private AlertPredicates() {}

    public static List<Candidate> evaluate(AlertRule rule, AlertSnapshot snapshot) {
        return switch (rule.type()) {
            case AGENT_STALE -> agentStale(rule, snapshot);
            case TRANSFER_STALLED -> transferStalled(rule, snapshot);
            case TRANSFER_FAILED -> transferFailed(rule, snapshot);
            case BUILD_FAILED -> buildFailed(rule, snapshot);
            case RELEASE_FAILED_OR_PARTIAL -> releaseFailed(rule, snapshot);
            case AGENT_RESOURCE -> agentResource(rule, snapshot);
            case SERVICE_FAILED -> serviceFailed(snapshot);
            case SERVICE_UNHEALTHY -> serviceUnhealthy(snapshot);
        };
    }

    private static List<Candidate> agentStale(AlertRule rule, AlertSnapshot snapshot) {
        int minutes = ((AlertRuleParams.AgentStale) rule.params()).staleMinutes();
        List<Candidate> out = new ArrayList<>();
        for (AgentRecord agent : snapshot.agents()) {
            if (agent.isRevoked()) {
                continue;
            }
            long age = minutesBetween(agent.lastSeenAt(), snapshot.now());
            out.add(new Candidate(
                    agent.id().value().toString(),
                    Long.toString(age),
                    Integer.toString(minutes),
                    age > minutes ? Verdict.TRUE : Verdict.FALSE));
        }
        return out;
    }

    private static List<Candidate> transferStalled(AlertRule rule, AlertSnapshot snapshot) {
        int minutes = ((AlertRuleParams.TransferStalled) rule.params()).stalledMinutes();
        List<Candidate> out = new ArrayList<>();
        for (TransferLedger.RecentTransfer recent : snapshot.transfers()) {
            TransferLedger.Transfer transfer = recent.transfer();
            if (transfer.state() != TransferLedger.State.IN_FLIGHT) {
                continue;
            }
            long age = minutesBetween(transfer.progressAt(), snapshot.now());
            Verdict verdict;
            if (age > minutes) {
                verdict = Verdict.TRUE;
            } else if (!snapshot.transfersComplete()) {
                verdict = Verdict.UNKNOWN;
            } else {
                verdict = Verdict.FALSE;
            }
            out.add(new Candidate(transfer.transferId(), Long.toString(age), Integer.toString(minutes), verdict));
        }
        return out;
    }

    private static List<Candidate> transferFailed(AlertRule rule, AlertSnapshot snapshot) {
        int window = ((AlertRuleParams.TransferFailed) rule.params()).windowMinutes();
        Instant floor = snapshot.now().minus(Duration.ofMinutes(window));
        List<Candidate> out = new ArrayList<>();
        for (TransferLedger.RecentTransfer recent : snapshot.transfers()) {
            TransferLedger.Transfer transfer = recent.transfer();
            if (transfer.state() != TransferLedger.State.FAILED
                    || transfer.updatedAt().isBefore(floor)) {
                continue;
            }
            out.add(new Candidate(transfer.transferId(), "1", "window=" + window + "m", Verdict.TRUE));
        }
        return out;
    }

    private static List<Candidate> buildFailed(AlertRule rule, AlertSnapshot snapshot) {
        AlertRuleParams.BuildFailed params = (AlertRuleParams.BuildFailed) rule.params();
        Instant floor = snapshot.now().minus(Duration.ofMinutes(params.windowMinutes()));
        Map<String, Integer> failures = new LinkedHashMap<>();
        for (BuildRun run : snapshot.runs()) {
            if (run.status() == BuildRunStatus.FAILED && !run.requestedAt().isBefore(floor)) {
                failures.merge(run.configId().toString(), 1, Integer::sum);
            }
        }
        List<Candidate> out = new ArrayList<>();
        for (var config : snapshot.configs()) {
            int count = failures.getOrDefault(config.id().toString(), 0);
            Verdict verdict;
            if (count > params.failures()) {
                verdict = Verdict.TRUE;
            } else if (!snapshot.runsComplete()) {
                verdict = Verdict.UNKNOWN;
            } else {
                verdict = Verdict.FALSE;
            }
            out.add(new Candidate(
                    config.id().toString(), Integer.toString(count), Integer.toString(params.failures()), verdict));
        }
        return out;
    }

    private static List<Candidate> agentResource(AlertRule rule, AlertSnapshot snapshot) {
        AlertRuleParams.AgentResource params = (AlertRuleParams.AgentResource) rule.params();
        Map<UUID, AlertSnapshot.AgentResource> samples = new HashMap<>();
        for (AlertSnapshot.AgentResource sample : snapshot.resources()) {
            samples.put(sample.agentId(), sample);
        }
        String threshold = threshold(params);
        List<Candidate> out = new ArrayList<>();
        for (AgentRecord agent : snapshot.agents()) {
            if (agent.isRevoked()) {
                continue;
            }
            AlertSnapshot.AgentResource sample = samples.get(agent.id().value());
            if (sample == null) {
                out.add(new Candidate(agent.id().value().toString(), "no-sample", threshold, Verdict.UNKNOWN));
                continue;
            }
            boolean breached = (params.cpuPercent() > 0 && sample.cpuPercent() > params.cpuPercent())
                    || (params.memoryPercent() > 0 && sample.memoryUsedRatio() * 100 > params.memoryPercent())
                    || (params.diskPercent() > 0 && sample.diskUsedRatio() * 100 > params.diskPercent())
                    || (params.load1() > 0 && sample.load1() > params.load1());
            out.add(new Candidate(
                    agent.id().value().toString(),
                    String.format(
                            Locale.ROOT,
                            "cpu=%.1f,mem=%.1f,disk=%.1f,load=%.2f",
                            sample.cpuPercent(),
                            sample.memoryUsedRatio() * 100,
                            sample.diskUsedRatio() * 100,
                            sample.load1()),
                    threshold,
                    breached ? Verdict.TRUE : Verdict.FALSE));
        }
        return out;
    }

    private static String threshold(AlertRuleParams.AgentResource params) {
        List<String> parts = new ArrayList<>();
        if (params.cpuPercent() > 0) {
            parts.add("cpu>" + params.cpuPercent());
        }
        if (params.memoryPercent() > 0) {
            parts.add("mem>" + params.memoryPercent());
        }
        if (params.diskPercent() > 0) {
            parts.add("disk>" + params.diskPercent());
        }
        if (params.load1() > 0) {
            parts.add("load>" + params.load1());
        }
        return String.join(",", parts);
    }

    /**
     * The mirror is the whole population: the control plane deletes a runtime row with its definition, so a
     * service that is gone is simply absent and the evaluator's complete-snapshot path resolves its old state.
     */
    private static List<Candidate> serviceFailed(AlertSnapshot snapshot) {
        List<Candidate> out = new ArrayList<>();
        for (ServiceRuntime runtime : snapshot.services()) {
            boolean failed = runtime.actualState() == ServiceActualState.FAILED;
            out.add(new Candidate(
                    runtime.serviceId().toString(),
                    runtime.actualState().name(),
                    "FAILED",
                    failed ? Verdict.TRUE : Verdict.FALSE));
        }
        return out;
    }

    /**
     * Only an explicit {@code UNHEALTHY} is true. A stopped service, a service with no probe and a service that
     * has not been probed yet all report {@code UNKNOWN}; none of them is evidence that the service is sick, and
     * a rule that guessed would page on every restart.
     */
    private static List<Candidate> serviceUnhealthy(AlertSnapshot snapshot) {
        List<Candidate> out = new ArrayList<>();
        for (ServiceRuntime runtime : snapshot.services()) {
            boolean unhealthy = runtime.health() == ServiceHealth.UNHEALTHY;
            out.add(new Candidate(
                    runtime.serviceId().toString(),
                    runtime.health().name(),
                    "UNHEALTHY",
                    unhealthy ? Verdict.TRUE : Verdict.FALSE));
        }
        return out;
    }

    private static List<Candidate> releaseFailed(AlertRule rule, AlertSnapshot snapshot) {
        int window = ((AlertRuleParams.ReleaseFailed) rule.params()).windowMinutes();
        Instant floor = snapshot.now().minus(Duration.ofMinutes(window));
        List<Candidate> out = new ArrayList<>();
        for (BuildReleaseBatch batch : snapshot.releases()) {
            if (batch.requestedAt().isBefore(floor)) {
                continue;
            }
            if (batch.status() == BuildReleaseBatchStatus.FAILED || batch.status() == BuildReleaseBatchStatus.PARTIAL) {
                out.add(new Candidate(batch.id().toString(), batch.status().name(), "1", Verdict.TRUE));
            }
        }
        return out;
    }

    private static long minutesBetween(Instant from, Instant now) {
        long seconds = Math.max(0, Duration.between(from, now).toSeconds());
        return seconds / 60;
    }
}
