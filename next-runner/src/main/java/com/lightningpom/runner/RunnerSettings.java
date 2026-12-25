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
package com.lightningpom.runner;

import static com.lightningpom.core.LaunchArgs.firstPresent;
import static com.lightningpom.core.LaunchArgs.isLoopback;
import static com.lightningpom.core.LaunchArgs.parse;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

/**
 * What an operator has to tell the build runner: where the control plane is, who this runner is, and
 * where to keep its identity. The shared option names are the agent's on purpose - one operator reading
 * two start scripts should not learn two vocabularies for the same fact.
 *
 * <p>Plain <code>ws://</code> is accepted only for a loopback host, for the same reason the agent's is:
 * the runner carries an Ed25519 private key.
 *
 * <p>{@code enrollmentCode} may be null: a runner that is already enrolled does not need it again.
 */
public record RunnerSettings(
        URI controlPlane,
        String runnerName,
        Path dataDirectory,
        Duration attemptTimeout,
        boolean unsecuredOverride,
        String enrollmentCode) {

    public static final String SERVER_OPTION = "--server";
    public static final String NAME_OPTION = "--name";
    public static final String DATA_OPTION = "--data";
    public static final String ALLOW_INSECURE_OPTION = "--allow-insecure-ws";
    public static final String ENROLLMENT_CODE_OPTION = "--code";

    public RunnerSettings {
        if (controlPlane == null) {
            throw new IllegalArgumentException("control plane URI is required");
        }
        if (runnerName == null || runnerName.isBlank()) {
            throw new IllegalArgumentException("runner name is required");
        }
        if (dataDirectory == null) {
            throw new IllegalArgumentException("data directory is required");
        }
        if (attemptTimeout.isNegative() || attemptTimeout.isZero()) {
            throw new IllegalArgumentException("attempt timeout must be positive");
        }
        if (!unsecuredOverride && "ws".equals(controlPlane.getScheme()) && !isLoopback(controlPlane)) {
            throw new IllegalArgumentException("refusing unencrypted ws:// to a non-local host; "
                    + "use wss:// or pass " + ALLOW_INSECURE_OPTION + " deliberately");
        }
        if (!"ws".equals(controlPlane.getScheme()) && !"wss".equals(controlPlane.getScheme())) {
            throw new IllegalArgumentException(
                    "control plane URI must be ws:// or wss://, got " + controlPlane.getScheme());
        }
    }

    public static RunnerSettings from(String[] args, Map<String, String> env) {
        Map<String, String> options = parse(args);

        String server = firstPresent(options.get(SERVER_OPTION), env.get("LIGHTNINGPOM_SERVER"));
        String name = firstPresent(options.get(NAME_OPTION), env.get("LIGHTNINGPOM_RUNNER_NAME"));
        String data = firstPresent(options.get(DATA_OPTION), env.get("LIGHTNINGPOM_DATA"));
        boolean insecure = options.containsKey(ALLOW_INSECURE_OPTION);
        String code = firstPresent(options.get(ENROLLMENT_CODE_OPTION), env.get("LIGHTNINGPOM_RUNNER_ENROLLMENT_CODE"));

        if (server == null) {
            throw new IllegalArgumentException(SERVER_OPTION + " or LIGHTNINGPOM_SERVER is required");
        }

        return new RunnerSettings(
                URI.create(server),
                name,
                Path.of(data == null ? "lightningpom-runner" : data),
                Duration.ofSeconds(15),
                insecure,
                code == null || code.isBlank() ? null : code.trim());
    }
}
