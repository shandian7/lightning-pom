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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Generates the detached helper that swaps the agent's release and restarts it. The agent writes this
 * script, launches it detached, and exits 0; the helper — not the agent — drives the service manager, so there
 * is no window where a dying agent races a supervisor's restart.
 *
 * <p>The layout it swaps is {@code <APP_HOME>/releases/<version>/} with a {@code current} pointer (a symlink on
 * POSIX, a junction on Windows). Rollback is repointing {@code current} at the old release and starting it; no
 * file is moved once a release is extracted. A flat install (app/ and bin/ at APP_HOME) is migrated on the first
 * upgrade: app/ becomes releases/<old>/app and the pointer is created.
 *
 * <p>Two health layers, deliberately split: this helper rolls back only on a LOCAL failure (swap failed, or the
 * service is not alive at the end of a 30s window). The control plane never rolls back on a timeout — network
 * jitter must not undo a good install — so a version that starts but cannot reconnect stays put for a human.
 */
public final class UpgradeHelper {

    public static final String SERVICE_NAME = "lightningpom-agent";
    public static final int HEALTH_WINDOW_SECONDS = 30;

    private UpgradeHelper() {}

    /** True when this platform has a helper implementation; both POSIX sh and Windows cmd are generated. */
    public static boolean platformSupported() {
        return true;
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * The POSIX helper. Variables are embedded rather than passed as arguments so a detached launch needs no
     * quoting of paths with spaces. {@code sh} is the baseline the package already requires.
     *
     * @param serviceManagerPrefix what to put in front of the service manager's commands - {@code sudo} for
     *     the runbook's shape, where a sudoers rule limited to the exact systemctl commands is what lets a
     *     non-root agent stop a system unit. Ignored for {@code systemd-polkit}, which by design execs no
     *     setuid binary: that prefix is the reason a unit cannot also set {@code NoNewPrivileges}
     */
    public static String posix(
            String appHome,
            String packagePath,
            String newVersion,
            String oldVersion,
            String serviceManager,
            String serviceManagerPrefix,
            String resultFile) {
        String prefix =
                serviceManagerPrefix == null || serviceManagerPrefix.isBlank() ? "" : serviceManagerPrefix.trim() + " ";
        List<String> lines = new ArrayList<>();
        lines.addAll(posixPreamble(appHome, packagePath, newVersion, oldVersion, serviceManager, prefix, resultFile));
        lines.addAll(posixExtract());
        lines.addAll(posixStopAndMigrate());
        lines.addAll(posixSwapAndVerify());
        return String.join("\n", lines) + "\n";
    }

    private static List<String> posixPreamble(
            String appHome,
            String packagePath,
            String newVersion,
            String oldVersion,
            String serviceManager,
            String prefix,
            String resultFile) {
        List<String> lines = new ArrayList<>();
        lines.add("#!/bin/sh");
        lines.add("# Detached self-upgrade helper. Swaps current, restarts, rolls back on local failure.");
        lines.add("set -u");
        lines.add("APP_HOME=" + quote(appHome));
        lines.add("PKG=" + quote(packagePath));
        lines.add("NEW_VER=" + quote(newVersion));
        lines.add("OLD_VER=" + quote(oldVersion));
        lines.add("MANAGER=" + quote(serviceManager));
        lines.add("RESULT=" + quote(resultFile));
        lines.add("cd \"$APP_HOME\" || { echo \"LOCAL_FAILED cannot cd APP_HOME\" > \"$RESULT\"; exit 1; }");
        lines.add("");
        lines.add("stop_service() {");
        lines.add("  case \"$MANAGER\" in");
        lines.add("    systemd) " + prefix + "systemctl stop " + SERVICE_NAME + " ;;");
        lines.add("    systemd-polkit) systemctl stop " + SERVICE_NAME + " ;;");
        lines.add("    winsw) bin/" + SERVICE_NAME + ".exe stop ;;");
        lines.add("    *) bin/stop.sh ;;");
        lines.add("  esac");
        lines.add("}");
        lines.add("start_service() {");
        lines.add("  case \"$MANAGER\" in");
        lines.add("    systemd) " + prefix + "systemctl start " + SERVICE_NAME + " ;;");
        lines.add("    systemd-polkit) systemctl start " + SERVICE_NAME + " ;;");
        lines.add("    winsw) bin/" + SERVICE_NAME + ".exe start ;;");
        lines.add("    *) bin/start.sh ;;");
        lines.add("  esac");
        lines.add("}");
        lines.add("alive() {");
        lines.add("  case \"$MANAGER\" in");
        lines.add("    systemd) " + prefix + "systemctl is-active --quiet " + SERVICE_NAME + " ;;");
        lines.add("    systemd-polkit) systemctl is-active --quiet " + SERVICE_NAME + " ;;");
        lines.add("    *) [ -s run/agent.pid ] && kill -0 \"$(cat run/agent.pid)\" 2>/dev/null ;;");
        lines.add("  esac");
        lines.add("}");
        lines.add("point() { rm -f current && ln -s \"releases/$1\" current; }");
        lines.add("");
        return lines;
    }

    private static List<String> posixExtract() {
        List<String> lines = new ArrayList<>();
        lines.add("# Extract the new release before touching the running one.");
        lines.add("mkdir -p \"releases/$NEW_VER\" || { echo \"LOCAL_FAILED mkdir\" > \"$RESULT\"; exit 1; }");
        lines.add(
                "tar xzf \"$PKG\" --strip-components=1 -C \"releases/$NEW_VER\" || { echo \"LOCAL_FAILED extract\" > \"$RESULT\"; exit 1; }");
        lines.add("# A full distribution package nests the release under releases/<version>/; flatten it.");
        lines.add("if [ -d \"releases/$NEW_VER/releases\" ]; then");
        lines.add("  INNER=$(ls -d \"releases/$NEW_VER\"/releases/*/ 2>/dev/null | head -n 1)");
        lines.add("  if [ -n \"$INNER\" ]; then");
        lines.add("    # The package's outer bin/ is the thin wrapper the service definitions point at, and");
        lines.add("    # the release's own scripts take that slot - so keep the wrapper aside first.");
        lines.add("    if [ -d \"releases/$NEW_VER/bin\" ]; then");
        lines.add("      mv \"releases/$NEW_VER/bin\" \"releases/$NEW_VER/.outer-bin\"");
        lines.add("    fi");
        lines.add("    rm -rf \"releases/$NEW_VER/app\" \"releases/$NEW_VER/VERSION\"");
        lines.add("    mv \"$INNER/app\" \"$INNER/bin\" \"$INNER/VERSION\" \"releases/$NEW_VER/\"");
        lines.add("  fi");
        lines.add("  rm -rf \"releases/$NEW_VER/releases\" \"releases/$NEW_VER/current\"");
        lines.add("fi");
        lines.add("");
        return lines;
    }

    private static List<String> posixStopAndMigrate() {
        List<String> lines = new ArrayList<>();
        lines.add("# The agent that launched this helper answers APPLY_ACK and then exits. Stopping the");
        lines.add("# service under it would SIGTERM the process before that answer left and make its exit");
        lines.add("# code non-zero, so give it a short window to let go first.");
        lines.add("i=0");
        lines.add(
                "while [ \"$i\" -lt 15 ] && [ -s run/agent.pid ] && kill -0 \"$(cat run/agent.pid)\" 2>/dev/null; do");
        lines.add("  sleep 1; i=$((i+1));");
        lines.add("done");
        lines.add("");
        lines.add("# The old agent must be stopped before the pointer moves, and while the flat install's own");
        lines.add("# scripts are still in place - they know where its pid file is, and the wrapper that");
        lines.add("# replaces them does not exist yet.");
        lines.add("# A stop that fails - the usual cause is the runbook's permission prerequisite not being");
        lines.add("# met - used to be ignored: the pointer moved anyway, `systemctl start` on a unit that was");
        lines.add("# still running did nothing, and the alive check passed on the old process. The ledger said");
        lines.add("# the upgrade failed while the machine had silently kept the old version behind a pointer");
        lines.add("# that says otherwise.");
        lines.add("if ! stop_service; then");
        lines.add("  echo \"LOCAL_FAILED stop-failed\" > \"$RESULT\"; exit 1;");
        lines.add("fi");
        lines.add("");
        lines.add("# First upgrade from a flat install: app/ becomes the old release, bin/ stays outer.");
        lines.add("if [ ! -e current ] && [ -d app ]; then");
        lines.add("  mkdir -p \"releases/$OLD_VER\"");
        lines.add("  mv app \"releases/$OLD_VER/app\"");
        lines.add("  # The old release gets the layout-compatible scripts, not the flat ones: the flat");
        lines.add("  # launcher writes its pid under the release directory instead of the install root.");
        lines.add("  [ -d \"releases/$NEW_VER/bin\" ] && cp -R \"releases/$NEW_VER/bin\" \"releases/$OLD_VER/bin\"");
        lines.add("  # The flat launcher looks for app/<jar> in the directory the move above just took away,");
        lines.add("  # so the install root needs the package's outer wrapper instead - it follows current.");
        lines.add("  if [ -d \"releases/$NEW_VER/.outer-bin\" ]; then");
        lines.add("    mkdir -p bin");
        lines.add("    cp -R \"releases/$NEW_VER/.outer-bin/.\" bin/");
        lines.add("  fi");
        lines.add("  point \"$OLD_VER\"");
        lines.add("fi");
        lines.add("rm -rf \"releases/$NEW_VER/.outer-bin\"");
        lines.add("");
        return lines;
    }

    private static List<String> posixSwapAndVerify() {
        List<String> lines = new ArrayList<>();
        lines.add("if ! point \"$NEW_VER\"; then");
        lines.add("  echo \"LOCAL_FAILED swap\" > \"$RESULT\"; point \"$OLD_VER\"; start_service; exit 1;");
        lines.add("fi");
        lines.add("if ! start_service; then");
        lines.add("  echo \"ROLLED_BACK start-failed\" > \"$RESULT\"; point \"$OLD_VER\"; start_service; exit 1;");
        lines.add("fi");
        lines.add("");
        lines.add("# Alive at the END of the window, not merely appeared once: a process that starts and crashes");
        lines.add("# must roll back. A version that stays up but cannot reconnect is the control plane's to judge.");
        lines.add("i=0");
        lines.add("while [ \"$i\" -lt " + HEALTH_WINDOW_SECONDS + " ]; do sleep 1; i=$((i+1)); done");
        lines.add("if alive; then");
        lines.add("  echo \"STARTED_NEW\" > \"$RESULT\"");
        lines.add("else");
        lines.add("  echo \"ROLLED_BACK not-alive\" > \"$RESULT\"; point \"$OLD_VER\"; start_service");
        lines.add("fi");
        return lines;
    }
    /**
     * The Windows helper via cmd. {@code current} is a junction (mklink /J), path-transparent so WinSW's static
     * arguments keep resolving; a text pointer file would not. Service control needs the ACL the runbook grants.
     */
    public static String windows(
            String appHome,
            String packagePath,
            String newVersion,
            String oldVersion,
            String serviceManager,
            String resultFile) {
        List<String> lines = new ArrayList<>();
        lines.add("@echo off");
        lines.add("rem Detached self-upgrade helper, Windows junction layout.");
        lines.add("setlocal EnableDelayedExpansion");
        lines.add("set \"APP_HOME=" + appHome + "\"");
        lines.add("set \"PKG=" + packagePath + "\"");
        lines.add("set \"NEW_VER=" + newVersion + "\"");
        lines.add("set \"OLD_VER=" + oldVersion + "\"");
        lines.add("set \"MANAGER=" + serviceManager + "\"");
        lines.add("set \"RESULT=" + resultFile + "\"");
        lines.add("cd /d \"%APP_HOME%\"");
        lines.add("mkdir \"releases\\%NEW_VER%\" 2>nul");
        lines.add("tar xzf \"%PKG%\" --strip-components=1 -C \"releases\\%NEW_VER%\"");
        lines.add("rem The package's outer bin/ is the thin wrapper the service definitions point at;");
        lines.add("rem keep it aside before the release's own scripts take that slot.");
        lines.add(
                "if exist \"releases\\%NEW_VER%\\bin\" move \"releases\\%NEW_VER%\\bin\" \"releases\\%NEW_VER%\\.outer-bin\" >nul");
        lines.add("if exist \"releases\\%NEW_VER%\\releases\" (");
        lines.add("  for /d %%D in (\"releases\\%NEW_VER%\\releases\\*\") do (");
        lines.add("    rem cmd's move into an existing directory MOVES INTO it, so the target is removed");
        lines.add("    rem first - otherwise the release's bin/ lands as bin\\bin and the launcher inside it");
        lines.add("    rem is one level too deep for the outer wrapper to find.");
        lines.add("    if exist \"releases\\%NEW_VER%\\app\" rmdir /S /Q \"releases\\%NEW_VER%\\app\"");
        lines.add("    if exist \"releases\\%NEW_VER%\\bin\" rmdir /S /Q \"releases\\%NEW_VER%\\bin\"");
        lines.add("    if exist \"releases\\%NEW_VER%\\VERSION\" del /Q \"releases\\%NEW_VER%\\VERSION\"");
        lines.add("    move \"%%~fD\\app\" \"releases\\%NEW_VER%\\app\" >nul");
        lines.add("    move \"%%~fD\\bin\" \"releases\\%NEW_VER%\\bin\" >nul");
        lines.add("    move \"%%~fD\\VERSION\" \"releases\\%NEW_VER%\\VERSION\" >nul");
        lines.add("  )");
        lines.add("  rmdir /S /Q \"releases\\%NEW_VER%\\releases\"");
        lines.add("  del /Q \"releases\\%NEW_VER%\\current\" 2>nul");
        lines.add(")");
        lines.add("if errorlevel 1 ( echo LOCAL_FAILED extract> \"%RESULT%\" & exit /b 1 )");
        lines.add("if not exist current if exist app (");
        lines.add("  mkdir \"releases\\%OLD_VER%\" 2>nul");
        lines.add("  move app \"releases\\%OLD_VER%\\app\" >nul");
        lines.add("  rem The flat launcher looks for app\\<jar> in the directory the move above just took");
        lines.add("  rem away, so the install root needs the package's outer wrapper instead - it follows");
        lines.add("  rem current. A flat install also carries no .bat at all, so the service cannot be");
        lines.add("  rem stopped or started without this.");
        lines.add(
                "  if exist \"releases\\%NEW_VER%\\.outer-bin\" xcopy \"releases\\%NEW_VER%\\.outer-bin\\*\" \"bin\\\" /E /I /Y /Q >nul");
        lines.add("  mklink /J current \"releases\\%OLD_VER%\" >nul");
        lines.add(")");
        lines.add("rmdir /S /Q \"releases\\%NEW_VER%\\.outer-bin\" 2>nul");
        lines.add("rem Wait for the agent that launched this helper to exit before stopping the service - its");
        lines.add("rem APPLY_ACK must leave, and its exit must be clean, before the wrapper takes it down.");
        lines.add("ping -n 4 127.0.0.1 >nul");
        lines.add("rem The old agent must be stopped before the pointer moves. A stop that fails used to be");
        lines.add("rem ignored: the pointer moved anyway, the start did nothing on a service that was still");
        lines.add("rem running, and the alive check passed on the old process - so the ledger said the");
        lines.add("rem upgrade failed while the machine kept the old version behind a pointer that said");
        lines.add("rem otherwise.");
        lines.add("if \"%MANAGER%\"==\"winsw\" ( bin\\" + SERVICE_NAME + ".exe stop ) else ( bin\\stop.bat )");
        lines.add("if errorlevel 1 ( echo LOCAL_FAILED stop-failed> \"%RESULT%\" & exit /b 1 )");
        lines.add("if exist current rmdir current 2>nul");
        lines.add("if exist current del /Q current");
        lines.add("mklink /J current \"releases\\%NEW_VER%\" >nul");
        lines.add(
                "if errorlevel 1 ( echo LOCAL_FAILED swap> \"%RESULT%\" & if exist current rmdir current 2>nul & if exist current del /Q current & mklink /J current \"releases\\%OLD_VER%\" >nul & goto start )");
        lines.add(":start");
        lines.add("if \"%MANAGER%\"==\"winsw\" ( bin\\" + SERVICE_NAME + ".exe start ) else ( bin\\start.bat )");
        lines.add("ping -n " + (HEALTH_WINDOW_SECONDS + 1) + " 127.0.0.1 >nul");
        lines.add(
                "if \"%MANAGER%\"==\"winsw\" ( bin\\" + SERVICE_NAME
                        + ".exe status | find \"Running\" >nul ) else ( if exist run\\agent.pid ( set /p PID=<run\\agent.pid & tasklist /fi \"PID eq !PID!\" | find \"!PID!\" >nul ) else ( exit /b 1 ) )");
        lines.add(
                "if errorlevel 1 ( echo ROLLED_BACK not-alive> \"%RESULT%\" & if exist current rmdir current 2>nul & if exist current del /Q current & mklink /J current \"releases\\%OLD_VER%\" >nul & goto startold )");
        lines.add("echo STARTED_NEW> \"%RESULT%\"");
        lines.add("exit /b 0");
        lines.add(":startold");
        lines.add("if \"%MANAGER%\"==\"winsw\" ( bin\\" + SERVICE_NAME + ".exe start ) else ( bin\\start.bat )");
        lines.add("exit /b 1");
        return String.join("\r\n", lines) + "\r\n";
    }

    /** Single-quotes a value for POSIX sh, escaping embedded single quotes. */
    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
