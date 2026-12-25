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
package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of a dispatched command, including any explicitly collected output chunks.
 *
 * <p>The trailing proof fields say under which rulebook and with which directory and environment the command
 * actually ran. They are nullable because an older agent does not send them, and they are additive because a
 * frame a peer only partly understands is decoded with the unknown fields dropped. The environment is
 * represented by its names and a digest of the values, never by the values themselves.
 *
 * <p>The 19 flat components are grouped into core, output and proof; old accessors delegate and the wire
 * shape is kept flat by the FrameCodec mixins.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record CommandResult(CommandResultCore core, CommandResultOutput output, CommandResultProof proof) {

    public static final OpaqueBytes EMPTY_SHA256 =
            OpaqueBytes.fromHex("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");

    public CommandResult {
        Objects.requireNonNull(core, "core");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(proof, "proof");
        Objects.requireNonNull(core.commandId(), "commandId");
        Objects.requireNonNull(core.stdoutSha256(), "stdoutSha256");
        Objects.requireNonNull(core.stderrSha256(), "stderrSha256");
        output = new CommandResultOutput(
                output.outputs() == null ? List.of() : List.copyOf(output.outputs()),
                Boolean.TRUE.equals(output.outputTruncated()),
                Boolean.TRUE.equals(output.outputStreamIncomplete()));
        List<String> envNames = proof.envNames() == null
                ? List.of()
                : proof.envNames().stream()
                        .filter(Objects::nonNull)
                        .distinct()
                        .sorted()
                        .toList();
        proof = new CommandResultProof(
                proof.policyId(),
                proof.cwdRootId(),
                proof.cwdRelative(),
                envNames,
                proof.envSha256(),
                proof.refusalCode(),
                proof.refusalField());
    }

    public CommandResult(
            String commandId,
            Integer exitCode,
            OpaqueBytes stdoutSha256,
            int stdoutBytes,
            OpaqueBytes stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean timedOut,
            boolean outputIncomplete) {
        this(
                commandId,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                timedOut,
                outputIncomplete,
                List.of(),
                false,
                false,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    /** The shape a control plane rebuilds when it overlays ordered output chunks on the agent's answer. */
    public CommandResult(
            String commandId,
            Integer exitCode,
            OpaqueBytes stdoutSha256,
            int stdoutBytes,
            OpaqueBytes stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean timedOut,
            boolean outputIncomplete,
            List<CommandOutput> outputs,
            Boolean outputTruncated,
            Boolean outputStreamIncomplete) {
        this(
                commandId,
                exitCode,
                stdoutSha256,
                stdoutBytes,
                stderrSha256,
                stderrBytes,
                truncated,
                timedOut,
                outputIncomplete,
                outputs,
                outputTruncated,
                outputStreamIncomplete,
                null,
                null,
                null,
                List.of(),
                null,
                null,
                null);
    }

    public CommandResult(
            String commandId,
            Integer exitCode,
            OpaqueBytes stdoutSha256,
            int stdoutBytes,
            OpaqueBytes stderrSha256,
            int stderrBytes,
            boolean truncated,
            boolean timedOut,
            boolean outputIncomplete,
            List<CommandOutput> outputs,
            Boolean outputTruncated,
            Boolean outputStreamIncomplete,
            String policyId,
            String cwdRootId,
            String cwdRelative,
            List<String> envNames,
            String envSha256,
            String refusalCode,
            String refusalField) {
        this(
                new CommandResultCore(
                        commandId,
                        exitCode,
                        stdoutSha256,
                        stdoutBytes,
                        stderrSha256,
                        stderrBytes,
                        truncated,
                        timedOut,
                        outputIncomplete),
                new CommandResultOutput(outputs, outputTruncated, outputStreamIncomplete),
                new CommandResultProof(
                        policyId, cwdRootId, cwdRelative, envNames, envSha256, refusalCode, refusalField));
    }

    public String commandId() {
        return core.commandId();
    }

    public Integer exitCode() {
        return core.exitCode();
    }

    public OpaqueBytes stdoutSha256() {
        return core.stdoutSha256();
    }

    public int stdoutBytes() {
        return core.stdoutBytes();
    }

    public OpaqueBytes stderrSha256() {
        return core.stderrSha256();
    }

    public int stderrBytes() {
        return core.stderrBytes();
    }

    public boolean truncated() {
        return core.truncated();
    }

    public boolean timedOut() {
        return core.timedOut();
    }

    public boolean outputIncomplete() {
        return core.outputIncomplete();
    }

    public List<CommandOutput> outputs() {
        return output.outputs();
    }

    public Boolean outputTruncated() {
        return output.outputTruncated();
    }

    public Boolean outputStreamIncomplete() {
        return output.outputStreamIncomplete();
    }

    public String policyId() {
        return proof.policyId();
    }

    public String cwdRootId() {
        return proof.cwdRootId();
    }

    public String cwdRelative() {
        return proof.cwdRelative();
    }

    public List<String> envNames() {
        return proof.envNames();
    }

    public String envSha256() {
        return proof.envSha256();
    }

    public String refusalCode() {
        return proof.refusalCode();
    }

    public String refusalField() {
        return proof.refusalField();
    }
}
