package com.lightningpom.controlplane.application;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildConfig;
import com.lightningpom.core.build.BuildConfigStore;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.build.BuildScheduleStore;
import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.build.GitCredentials;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.build.GitRepositoryCipher;
import com.lightningpom.core.build.GitRepositoryStore;
import com.lightningpom.core.build.RepositoryKind;
import com.lightningpom.core.port.BuildGateway;
import com.lightningpom.core.usecase.StartBuildRunUseCase;
import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * One scan of the build schedule table.
 *
 * <p>Every control-plane instance runs this scan; the database row is the lock. A scan only starts a build
 * after the conditional claim succeeds, so two instances that see the same due row still produce one run. The
 * next occurrence is written after the attempt (including a failed attempt) so one bad configuration cannot
 * pin the scan on the same minute forever. A process that dies between claim and advance loses its lease
 * after {@link #LEASE}; the next scan picks the row up.
 *
 * <p>An SVN configuration that builds only new commits is polled before a run is written (M13b-4): one
 * {@code svn info --show-item revision} through a {@code build.svn} runner, compared with the revision the last
 * successful run built. The same revision advances the timer without creating a run - a poll is not a build,
 * and the history must not fill with checkouts that found nothing. Git keeps its existing shape: the clone
 * happens on the runner and the comparison is made there, because there is no cheap remote read without a
 * fetch.
 */
public final class BuildCronScheduler {

    private static final System.Logger LOG = System.getLogger(BuildCronScheduler.class.getName());

    static final int SCAN_LIMIT = 16;
    static final Duration LEASE = Duration.ofMinutes(1);

    private final BuildConfigStore configs;
    private final BuildScheduleStore schedules;
    private final StartBuildRunUseCase starts;
    private final GitRepositoryStore repositories;
    private final GitRepositoryCipher cipher;
    private final BuildRunStore runs;
    private final BuildGateway gateway;
    private final String owner = UUID.randomUUID().toString();
    private final ZoneId zone = ZoneId.systemDefault();
    private final Clock clock;

    public BuildCronScheduler(
            BuildConfigStore configs,
            BuildScheduleStore schedules,
            StartBuildRunUseCase starts,
            GitRepositoryStore repositories,
            GitRepositoryCipher cipher,
            BuildRunStore runs,
            BuildGateway gateway,
            Clock clock) {
        this.configs = configs;
        this.schedules = schedules;
        this.starts = starts;
        this.repositories = repositories;
        this.cipher = cipher;
        this.runs = runs;
        this.gateway = gateway;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${lightningpom.build.cron-scan-millis:30000}")
    public void scan() {
        tick(clock.instant());
    }

    /** A testable single pass: claim each due row, start at most once, then move its timer forward. */
    public void tick(Instant now) {
        for (BuildScheduleStore.DueSchedule due : schedules.due(now, SCAN_LIMIT)) {
            if (!schedules.claim(due.tenant(), due.configId(), now, now.plus(LEASE), owner)) {
                continue;
            }
            Optional<BuildConfig> found = configs.find(due.tenant(), due.configId());
            if (found.isEmpty() || found.get().scheduleCron() == null) {
                schedules.delete(due.tenant(), due.configId());
                continue;
            }
            BuildConfig config = found.get();
            try {
                if (shouldStart(due.tenant(), config)) {
                    starts.startFromCron(due.tenant(), due.configId(), now);
                }
            } catch (RuntimeException failed) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "build cron tick failed config=" + due.configId() + " tenant=" + due.tenant(),
                        failed);
            } finally {
                advance(due, config, now);
            }
        }
    }

    /**
     * Whether this tick has anything to build. A git configuration and an SVN row with no "only new commits"
     * filter (or no successful run to compare with) answer yes; an SVN row that builds only new commits asks a
     * runner for the repository's revision and answers no when it is the one the last run built.
     */
    private boolean shouldStart(TenantId tenant, BuildConfig config) {
        if (!config.newCommitOnly()) {
            return true;
        }
        Optional<GitRepository> found = repositories.find(tenant, config.repositoryId());
        if (found.isEmpty() || found.get().kind() != RepositoryKind.SVN) {
            // A missing row is left to the start path, which names it; git compares after its clone.
            return true;
        }
        Optional<String> last = runs.findLastSucceededRevision(tenant, config.id());
        if (last.isEmpty()) {
            return true;
        }
        GitRepository repository = found.get();
        GitCredentials credentials = cipher.open(repository.displaySecret());
        AgentRecord runner = gateway.chooseRunner(tenant, null, RepositoryKind.SVN);
        SvnInfoRequest request = new SvnInfoRequest(
                UUID.randomUUID().toString(),
                repository.svnUrl(),
                svnRef(config.branch()),
                new BuildAuth(credentials.username(), credentials.password(), credentials.privateKey()),
                repository.svnTrustAnchor(),
                SvnInfoRequest.DEFAULT_TIMEOUT_MILLIS);
        SvnInfoResult answer = gateway.readSvnRevision(runner, request);
        if (!answer.succeeded()) {
            throw new IllegalStateException("svn poll failed: " + answer.failed());
        }
        return !answer.revision().equals(last.get());
    }

    /** The revision a run would check out, from the configuration's ref: HEAD or a pinned number (M13b-2). */
    private static String svnRef(String branch) {
        return branch != null && branch.matches("HEAD|[0-9]{1,18}") ? branch : null;
    }

    private void advance(BuildScheduleStore.DueSchedule due, BuildConfig config, Instant now) {
        try {
            Instant next = CronSchedule.parse(config.scheduleCron()).nextAfter(now, zone);
            schedules.advance(due.tenant(), due.configId(), next);
        } catch (RuntimeException failed) {
            LOG.log(
                    System.Logger.Level.ERROR,
                    "build cron next occurrence failed config=" + due.configId() + " tenant=" + due.tenant(),
                    failed);
            schedules.delete(due.tenant(), due.configId());
        }
    }
}
