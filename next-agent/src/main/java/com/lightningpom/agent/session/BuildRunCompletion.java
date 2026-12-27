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
package com.lightningpom.agent.session;

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Runs one task to its one terminal, whatever kind it was, acknowledges a stop frame against that terminal, and
 * sends the one end frame - releasing the slot before the end frame so a late cancel cannot find it occupied.
 */
final class BuildRunCompletion {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private BuildRunCompletion() {}

    static void complete(
            AgentFrameSender sender,
            BooleanSupplier closing,
            String requestId,
            ActiveBuildState build,
            Supplier<BuildOutcome> task,
            Runnable releaseSlot) {
        BuildOutcome outcome = null;
        String failed = null;
        boolean descendantsExited = true;
        String commitSha = null;
        String sourceRevision = null;
        try {
            outcome = task.get();
        } catch (BuildFailedException e) {
            failed = e.reason();
            descendantsExited = e.descendantsExited();
            commitSha = e.commitSha();
            LOG.log(System.Logger.Level.WARNING, "build " + requestId + " ended: " + e.reason());
        } catch (RuntimeException e) {
            failed = "RUNNER_ERROR";
            LOG.log(
                    System.Logger.Level.WARNING,
                    "build " + requestId + " failed inside the runner: "
                            + e.getClass().getSimpleName());
        } finally {
            build.ended = true;
            releaseSlot.run();
        }
        acknowledge(
                sender,
                closing,
                build.cancel,
                outcome == null ? null : outcome.exitCode(),
                failed,
                descendantsExited,
                build.cancel != null && !descendantsExited ? StageExitResult.TIMEOUT : null);
        if (!closing.getAsBoolean() && !build.sendFailed && !build.sessionGone) {
            if (outcome != null) {
                end(
                        sender,
                        closing,
                        requestId,
                        outcome.exitCode(),
                        null,
                        build.truncated,
                        outcome.commitSha(),
                        outcome.sourceRevision(),
                        outcome.skipped());
            } else {
                end(sender, closing, requestId, null, failed, build.truncated, commitSha, sourceRevision, false);
            }
        }
    }

    static void acknowledge(
            AgentFrameSender sender,
            BooleanSupplier closing,
            BuildCancel cancel,
            Integer exitCode,
            String failed,
            boolean descendantsExited,
            StageExitResult forced) {
        if (cancel == null || !cancel.ackRequired() || closing.getAsBoolean()) {
            return;
        }
        StageExitResult result = forced != null
                ? forced
                : descendantsExited
                        ? (failed == null || "CANCELLED".equals(failed)
                                ? StageExitResult.EXITED
                                : StageExitResult.ALREADY_EXITED)
                        : StageExitResult.TIMEOUT;
        try {
            sender.send(
                    MsgType.STAGE_EXIT_ACK,
                    new StageExitAck(
                            cancel.runId(),
                            cancel.stageRunId(),
                            cancel.attempt(),
                            cancel.ackToken(),
                            exitCode,
                            null,
                            null,
                            descendantsExited,
                            result));
        } catch (RuntimeException e) {
            // The acknowledgement could not be sent, so the platform will not hear that the tree is gone and
            // will close the cancellation as a timeout. That is the designed failure, but it is worth saying
            // out loud: a silent debug line here would leave the operator with a stuck cancellation and no
            // reason for it.
            LOG.log(System.Logger.Level.WARNING, "could not acknowledge build cancellation " + cancel.requestId(), e);
        }
    }

    static void end(
            AgentFrameSender sender,
            BooleanSupplier closing,
            String requestId,
            Integer exitCode,
            String failed,
            boolean truncated,
            String commitSha,
            boolean skipped) {
        end(sender, closing, requestId, exitCode, failed, truncated, commitSha, null, skipped);
    }

    @SuppressWarnings("PMD.ExcessiveParameterList")
    static void end(
            AgentFrameSender sender,
            BooleanSupplier closing,
            String requestId,
            Integer exitCode,
            String failed,
            boolean truncated,
            String commitSha,
            String sourceRevision,
            boolean skipped) {
        if (closing.getAsBoolean()) {
            return;
        }
        try {
            sender.send(
                    MsgType.BUILD_END,
                    new BuildEnd(requestId, exitCode, failed, truncated, commitSha, sourceRevision, skipped));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the end of build " + requestId);
        }
    }
}
