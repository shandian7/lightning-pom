/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.agent.upgrade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The helper the worker writes is a promise about what will run detached, so the generated
 * text is asserted line by line rather than trusted: the swap shape, the service-manager branches, the
 * flatten of a full distribution package, the alive window at the END of thirty seconds, and the
 * rollback lines that switch back to the old release.
 */
class UpgradeHelperTest {

    @Test
    void thePosixHelperStopsSwapsStartsAndChecksAliveAtTheEndOfTheWindow() {
        String script = UpgradeHelper.posix(
                "/app", "/data/upgrade/pkg.tar.gz", "9.9.9", "1.0.0", "none", "", "/data/upgrade/result.txt");

        assertTrue(script.startsWith("#!/bin/sh"), "the detached launch is sh and nothing else");
        assertTrue(script.contains("bin/stop.sh"), "the none manager stops through the outer wrapper");
        assertTrue(script.contains("bin/start.sh"), "the none manager starts through the outer wrapper");
        assertTrue(script.contains("point() { rm -f current && ln -s"), "the swap replaces a shipped text pointer");
        assertTrue(script.contains("--strip-components=1"), "the package is a full distribution archive");
        assertTrue(script.contains("rm -rf \"releases/$NEW_VER/releases\""), "the nested release is flattened");
        assertTrue(script.contains("releases/$OLD_VER"), "the rollback repoints the old release");
        assertTrue(script.contains("while [ \"$i\" -lt 30 ]"), "the alive window is thirty seconds");
        assertTrue(script.contains("STARTED_NEW"), "success is recorded for the next boot to report");
        assertTrue(script.contains("ROLLED_BACK"), "a machine not alive at the window's end rolls back");
    }

    /**
     * The flat-install first hop used to take the machine down.
     *
     * <p>The flat layout is {@code APP_HOME/app} plus {@code APP_HOME/bin}, with no {@code current}. The
     * helper's migration branch moved {@code app} into {@code releases/<old>/app} but never installed the
     * package's outer wrapper into {@code APP_HOME/bin} - so {@code APP_HOME/bin/start.sh} was still the
     * flat launcher, and the flat launcher looks for {@code app/<jar>} in the directory the migration had
     * just moved away. The start failed, the helper rolled back, the rollback started the same broken
     * launcher, and the agent stayed down until a human intervened. The wrapper is what follows the
     * {@code current} pointer, so the migration has to put it there.
     */
    @Test
    void thePolkitManagerRestartsWithoutSetuidEvenWhenAPrefixIsConfigured() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "systemd-polkit", "sudo", "/r");

        assertTrue(
                script.contains("systemd-polkit) systemctl stop lightningpom-agent ;;"),
                "the polkit path stops the unit through PID 1, not through a setuid binary");
        assertTrue(
                script.contains("systemd-polkit) systemctl start lightningpom-agent ;;"), "and starts it the same way");
        assertTrue(
                script.contains("systemd-polkit) systemctl is-active --quiet lightningpom-agent ;;"),
                "the alive check is unprivileged too, so it also skips the prefix");
        assertFalse(
                script.contains("systemd-polkit) sudo"),
                "a configured prefix must not leak into the polkit path: under NoNewPrivileges that command"
                        + " cannot gain privilege, and the upgrade would fail at the stop");
    }

    @Test
    void theFlatMigrationInstallsTheOuterWrapperOverTheFlatLauncher() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "none", "", "/r");

        assertTrue(
                script.contains("mv \"releases/$NEW_VER/bin\" \"releases/$NEW_VER/.outer-bin\""),
                "the package's outer wrapper is kept aside before the release's own scripts take that slot");
        assertTrue(
                script.contains("cp -R \"releases/$NEW_VER/.outer-bin/.\" bin/"),
                "the migration installs the outer wrapper into the install root - without it the flat launcher"
                        + " stays and looks for a jar in a directory the migration just moved away");
        assertTrue(
                script.indexOf("stop_service") < script.indexOf("cp -R \"releases/$NEW_VER/.outer-bin/.\" bin/"),
                "the running agent is stopped while the flat launcher is still in place - the wrapper that"
                        + " replaces it does not exist yet, and the flat launcher knows where its pid file is");
        assertTrue(
                script.contains("rm -rf \"releases/$NEW_VER/.outer-bin\""),
                "the aside copy does not stay in the release directory");
    }

    /**
     * The old release needs scripts that belong to the release layout. The flat ones compute the install
     * root from their own location, so a copy of them inside {@code releases/<old>/bin} would put the pid
     * file under the release directory instead of the install root.
     */
    @Test
    void theOldReleaseGetsTheLayoutCompatibleScriptsRatherThanTheFlatOnes() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "none", "", "/r");

        assertTrue(
                script.contains("cp -R \"releases/$NEW_VER/bin\" \"releases/$OLD_VER/bin\""),
                "the old release carries the release-layout scripts");
        assertFalse(
                script.contains("cp -R bin \"releases/$OLD_VER/bin\""),
                "the flat scripts are copied into the old release - they compute the install root from their"
                        + " own location and would write the pid file under the release directory");
    }

    /**
     * Cmd's {@code move} into an existing directory moves <em>into</em> it. The full distribution
     * package already carries a top-level {@code bin/}, so the release's own {@code bin} landed as
     * {@code bin\bin} - a shape the POSIX branch never produced, because it removed the target first.
     */
    @Test
    void theWindowsHelperRemovesTheTargetBeforeMovingTheReleaseBin() {
        String script = UpgradeHelper.windows("C:\\app", "C:\\p", "9.9.9", "1.0.0", "winsw", "C:\\r");

        assertTrue(
                script.contains("if exist \"releases\\%NEW_VER%\\bin\" rmdir /S /Q \"releases\\%NEW_VER%\\bin\""),
                "the target is removed before the move - cmd moves into an existing directory, which is how"
                        + " the release's bin became bin\\bin");
        assertTrue(
                script.indexOf("rmdir /S /Q \"releases\\%NEW_VER%\\bin\"")
                        < script.indexOf("move \"%%~fD\\bin\" \"releases\\%NEW_VER%\\bin\""),
                "the removal comes before the move");
    }

    /**
     * The Windows flat hop has the same defect as the POSIX one, and one more: a flat install carries no
     * {@code .bat} launcher at all, so the helper could neither stop nor start the service.
     */
    @Test
    void theWindowsFlatMigrationInstallsTheOuterWrapperWithItsBatchFiles() {
        String script = UpgradeHelper.windows("C:\\app", "C:\\p", "9.9.9", "1.0.0", "none", "C:\\r");

        assertTrue(
                script.contains("move \"releases\\%NEW_VER%\\bin\" \"releases\\%NEW_VER%\\.outer-bin\""),
                "the outer wrapper is kept aside before the release's own scripts take the slot");
        assertTrue(
                script.contains("xcopy \"releases\\%NEW_VER%\\.outer-bin\\*\" \"bin\\\" /E /I /Y /Q"),
                "the migration installs the outer wrapper - and with it the .bat launchers a flat install"
                        + " never had");
    }

    @Test
    void theSystemdHelperAsksTheServiceManagerNotTheBareScripts() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "systemd", "", "/r");

        assertTrue(script.contains("systemctl stop lightningpom-agent"));
        assertTrue(script.contains("systemctl start lightningpom-agent"));
        assertTrue(script.contains("systemctl is-active --quiet lightningpom-agent"), "is-active, not a pid file");
    }

    /**
     * A systemd unit is a system service, so stopping it needs privilege the agent's own account does
     * not have - the runbook grants it with a sudoers rule limited to the exact systemctl commands. That
     * rule only bites when the command carries the sudo prefix, so the prefix is configuration.
     */
    @Test
    void theSystemdHelperCarriesTheConfiguredPrivilegePrefix() {
        String withSudo = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "systemd", "sudo", "/r");

        assertTrue(withSudo.contains("sudo systemctl stop lightningpom-agent"), "the stop is prefixed");
        assertTrue(withSudo.contains("sudo systemctl start lightningpom-agent"), "the start is prefixed");
        assertTrue(
                withSudo.contains("sudo systemctl is-active --quiet lightningpom-agent"),
                "the alive check is prefixed too - an unprefixed is-active reads the agent's own units");

        String withoutSudo = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "systemd", "", "/r");
        assertTrue(
                withoutSudo.contains("systemctl stop lightningpom-agent"),
                "an empty prefix leaves the command alone, for a user-level unit or a root agent");
        assertFalse(withoutSudo.contains("sudo systemctl"), "an empty prefix does not invent one");
    }

    /**
     * A stop that fails must stop the upgrade. The failure used to be ignored: the pointer moved
     * anyway, {@code systemctl start} on a unit that was still running did nothing, and the alive check
     * passed on the old process - so the ledger said the upgrade failed while the machine kept the old
     * version behind a pointer that said otherwise.
     */
    @Test
    void aFailedStopEndsTheUpgradeBeforeThePointerMoves() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "systemd", "sudo", "/r");

        int stop = script.indexOf("if ! stop_service; then");
        int point = script.indexOf("if ! point \"$NEW_VER\"; then");
        assertTrue(stop > 0, "the stop is checked");
        assertTrue(stop < point, "the stop is checked before the pointer moves");
        assertTrue(
                script.contains("LOCAL_FAILED stop-failed"),
                "the failure is recorded, so the control plane is told the machine was left alone");
    }

    /** The Windows helper checks its stop too - the same shape, the same reason. */
    @Test
    void theWindowsHelperAlsoEndsTheUpgradeWhenTheStopFails() {
        String script = UpgradeHelper.windows("C:\\app", "C:\\p", "9.9.9", "1.0.0", "winsw", "C:\\r");

        assertTrue(script.contains("LOCAL_FAILED stop-failed"), "the failure is recorded");
        assertTrue(
                script.indexOf("LOCAL_FAILED stop-failed")
                        < script.indexOf("mklink /J current \"releases\\%NEW_VER%\""),
                "the stop is checked before the pointer moves");
    }

    /**
     * The helper is launched while the agent is still running, and the agent exits right after
     * answering APPLY - stopping the service first would SIGTERM it before that answer left and make its
     * exit code non-zero.
     */
    @Test
    void thePosixHelperLetsTheLauncherExitBeforeStoppingTheService() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "none", "", "/r");

        int wait = script.indexOf("kill -0 \"$(cat run/agent.pid)\"");
        int stop = script.indexOf("if ! stop_service; then");
        assertTrue(wait > 0, "the helper waits for the launcher's pid to disappear");
        assertTrue(wait < stop, "the wait comes before the service is stopped");
    }

    /**
     * The POSIX helper's winsw branch looked for the executable at the install root while the
     * Windows branch looked in {@code bin/}. The executable lives beside the service definition, so the
     * root path was wrong - and WinSW has no meaning on a POSIX machine at all, which is why the agent
     * now refuses that combination outright.
     */
    @Test
    void thePosixHelperLooksForTheWinswExecutableBesideTheServiceDefinition() {
        String script = UpgradeHelper.posix("/app", "/p", "9.9.9", "1.0.0", "winsw", "", "/r");

        assertTrue(script.contains("bin/lightningpom-agent.exe stop"), "the executable is in bin/");
        assertTrue(script.contains("bin/lightningpom-agent.exe start"), "the executable is in bin/");
        assertFalse(
                script.contains("./lightningpom-agent.exe"),
                "the install-root path was the wrong one - the executable is not there");
    }

    @Test
    void theWindowsHelperReplacesATextPointerAndUsesAJunction() {
        String script = UpgradeHelper.windows(
                "C:\\app", "C:\\data\\upgrade\\pkg.tar.gz", "9.9.9", "1.0.0", "winsw", "C:\\data\\result.txt");

        assertTrue(script.contains("setlocal EnableDelayedExpansion"), "the alive check reads a pid file");
        assertTrue(script.contains("rmdir current 2>nul"), "a junction is removed with rmdir");
        assertTrue(script.contains("del /Q current"), "the shipped text pointer is removed with del");
        assertTrue(script.contains("bin\\lightningpom-agent.exe stop"), "winsw is driven through the outer bin");
        assertTrue(script.contains("mklink /J current \"releases\\%NEW_VER%\""), "current is a junction");
        assertTrue(script.contains("mklink /J current \"releases\\%OLD_VER%\""), "rollback is the same swap");
        assertTrue(script.contains("ping -n 31 "), "the alive window is thirty seconds");
        assertTrue(script.contains("\r\n"), "cmd needs CRLF line endings");
    }

    @Test
    void theInstallRootIsTheDirectoryHoldingReleases(@TempDir Path dir) throws Exception {
        Path staged = dir.resolve("install/releases/9.9.9/app/next-agent.jar");
        Files.createDirectories(staged.getParent());
        assertEquals(dir.resolve("install"), UpgradeConfig.appHomeFromJar(staged), "the outer root is the answer");

        Path flat = dir.resolve("flat/app/next-agent-1.0.0.jar");
        Files.createDirectories(flat.getParent());
        assertEquals(dir.resolve("flat"), UpgradeConfig.appHomeFromJar(flat), "a flat install keeps its own root");
    }
}
