package com.lightningpom.controlplane.config;

import com.lightningpom.controlplane.application.PlatformUpgradeExecutor;
import com.lightningpom.controlplane.application.UpdateCheckService;
import com.lightningpom.controlplane.application.UpgradeJobService;
import com.lightningpom.controlplane.application.UpgradeOutcomeReporter;
import com.lightningpom.controlplane.upgrade.GiteeReleaseChannel;
import com.lightningpom.controlplane.upgrade.LocalReleaseChannel;
import com.lightningpom.controlplane.upgrade.ReleaseFetcher;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.system.BackupHook;
import com.lightningpom.core.system.ReleaseChannel;
import com.lightningpom.core.system.ReleasePackageStore;
import com.lightningpom.core.system.RestartHook;
import com.lightningpom.core.system.UpgradeJobStore;
import com.lightningpom.core.system.UpgradePackage;
import com.lightningpom.core.usecase.ListFleetAgentsUseCase;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The release source and the executor around it (P1-P2). A blank {@code channel-repo} means the air-gapped
 * channel: the deployment's own {@code upgrades/} directory, which is the same directory the precheck reads.
 * A configured repo means Gitee; the address is deployment configuration and never a request parameter. A
 * private release repository additionally sets the opt-in {@code channel-token}; a blank one (the default)
 * sends no credential anywhere, which is the public-repository posture the design started from.
 *
 * <p>The restart hook is the one deployment-specific seam. With no {@code restart-command} it records and
 * reports {@code false}, and the executor refuses to claim a restart that will not happen - a control plane
 * that says "upgraded" while nothing came back is the worst possible outcome of this component.
 */
@Configuration(proxyBeanMethods = false)
public class UpdateConfiguration {

    private static final Logger log = LoggerFactory.getLogger(UpdateConfiguration.class);

    @Bean
    ReleaseChannel releaseChannel(
            @Value("${lightningpom.upgrade.channel-repo:}") String repo,
            @Value("${lightningpom.upgrade.channel-token:}") String token,
            @Value("${lightningpom.upgrade.channel-timeout-seconds:10}") long timeoutSeconds,
            @Value("${lightningpom.system.upgrade-dir:upgrades}") String directory) {
        if (repo.isBlank()) {
            return new LocalReleaseChannel(Path.of(directory));
        }
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        return new GiteeReleaseChannel(http, repo, Duration.ofSeconds(timeoutSeconds), token, 100);
    }

    @Bean
    ReleasePackageStore releasePackages(
            @Value("${lightningpom.upgrade.channel-token:}") String token,
            @Value("${lightningpom.upgrade.channel-timeout-seconds:10}") long timeoutSeconds) {
        HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(timeoutSeconds))
                .build();
        return new ReleaseFetcher(http, Duration.ofSeconds(timeoutSeconds), token);
    }

    /** Where the delivery keeps its {@code releases/} and {@code current} pointer. */
    @Bean
    Path upgradeInstallRoot(@Value("${lightningpom.upgrade.install-root:}") String root) {
        return root.isBlank() ? Path.of(".") : Path.of(root);
    }

    /**
     * The deployment's restart answer (T333). An explicit {@code restart-command} always wins. When it is blank
     * this falls back to the delivery's own {@code <install-root>/bin/restart.sh}, so a standard install closes
     * the upgrade loop out of the box while a bespoke deployment keeps full control. With neither present the
     * hook records and refuses: the executor then reports the restart was not requested instead of pretending
     * the process came back.
     *
     * <p>The executable is a {@link CommandRestartHook}, which runs the command bounded and reports its exit
     * code and output - a hook that only logged and returned true would turn an unconfigured deployment into a
     * false "upgraded" job.
     */
    @Bean
    RestartHook restartHook(
            @Value("${lightningpom.upgrade.restart-command:}") String command,
            @Value("${lightningpom.upgrade.restart-timeout-seconds:60}") long timeoutSeconds,
            Path upgradeInstallRoot) {
        List<String> argv = CommandRestartHook.parse(command);
        if (argv.isEmpty()) {
            Path delivery = upgradeInstallRoot.resolve("bin").resolve("restart.sh");
            if (Files.isRegularFile(delivery) && Files.isExecutable(delivery)) {
                argv = List.of(delivery.toAbsolutePath().toString());
                log.info("no restart-command configured; using the delivery's {}", delivery);
            }
        }
        if (argv.isEmpty()) {
            log.warn(
                    "an upgrade asked to restart but neither lightningpom.upgrade.restart-command nor the"
                            + " delivery's bin/restart.sh is available; the executor will report the restart as"
                            + " not requested ({})",
                    "upgrade");
            return reason -> false;
        }
        return new CommandRestartHook(argv, Duration.ofSeconds(timeoutSeconds));
    }

    /**
     * The pre-upgrade backup. A blank command means this deployment has no backup step, and the executor
     * refuses to swap the pointer for that - unless {@code require-backup=false} says the risk was accepted out
     * loud, which is the one place this build lets an operator trade the rollback plan for convenience.
     *
     * <p>What the command prints on success is recorded on the job as the artifact, so an operator reading the
     * progress card sees which file or dump the upgrade was taken against: {@code mysqldump ... && echo
     * /var/backups/lightningpom-$(date +%s).sql} is the shape this is meant for.
     */
    @Bean
    BackupHook backupHook(
            @Value("${lightningpom.upgrade.backup-command:}") String command,
            @Value("${lightningpom.upgrade.backup-timeout-seconds:900}") long timeoutSeconds) {
        return reason -> {
            if (command.isBlank()) {
                log.info(
                        "no pre-upgrade backup step is configured ({}); the executor decides whether that is"
                                + " acceptable for this deployment",
                        reason);
                return Optional.empty();
            }
            try {
                Process process = new ProcessBuilder(command.split(" "))
                        .redirectErrorStream(true)
                        .start();
                String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    throw new IllegalStateException(
                            "the backup command did not finish within " + timeoutSeconds + " seconds");
                }
                int code = process.exitValue();
                if (code != 0) {
                    throw new IllegalStateException("the backup command exited " + code + ": " + printed);
                }
                return printed.isEmpty() ? Optional.of("the backup command reported success") : Optional.of(printed);
            } catch (IOException | InterruptedException refused) {
                if (refused instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("the backup command could not run: " + refused.getMessage(), refused);
            }
        };
    }

    @Bean
    UpdateCheckService updateCheckService(
            ReleaseChannel channel, ListFleetAgentsUseCase fleet, PlatformAdminStore platformAdmins) {
        return new UpdateCheckService(channel, fleet, platformAdmins);
    }

    @Bean
    UpgradeJobService upgradeJobService(UpgradeJobStore jobs, PlatformAdminStore platformAdmins, Clock clock) {
        return new UpgradeJobService(jobs, platformAdmins, clock);
    }

    @Bean
    PlatformUpgradeExecutor platformUpgradeExecutor(
            ReleaseChannel channel,
            ReleasePackageStore packages,
            UpgradeJobService jobs,
            RestartHook restart,
            BackupHook backup,
            @Value("${lightningpom.upgrade.require-backup:true}") boolean requireBackup,
            @Value("${lightningpom.system.upgrade-public-key:}") String publicKey,
            Path upgradeInstallRoot,
            @Value("${lightningpom.upgrade.health-window-seconds:30}") long healthWindowSeconds,
            Clock clock) {
        return new PlatformUpgradeExecutor(
                channel,
                packages,
                jobs,
                restart,
                backup,
                requireBackup,
                UpgradePackage.parseTrust(publicKey),
                upgradeInstallRoot,
                Duration.ofSeconds(healthWindowSeconds),
                clock);
    }

    @Bean
    UpgradeOutcomeReporter upgradeOutcomeReporter(
            UpgradeJobStore jobs, UpgradeJobService service, Path upgradeInstallRoot, Clock clock) {
        return new UpgradeOutcomeReporter(jobs, service, upgradeInstallRoot, clock);
    }
}
