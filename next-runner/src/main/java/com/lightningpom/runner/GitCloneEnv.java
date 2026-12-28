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

import com.lightningpom.core.build.BuildJob;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** The credential environment one clone runs under: askpass or an identity file, never a secret on the command line. */
final class GitCloneEnv {

    private GitCloneEnv() {}

    static void apply(ProcessBuilder builder, BuildJob job, Path buildDir, List<Path> helpers) throws IOException {
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        if (job.password() != null && !job.password().isEmpty()) {
            Path askpass = BuildCredentials.writeAskpass(buildDir, helpers);
            builder.environment().put("GIT_ASKPASS", askpass.toString());
            builder.environment().put("LIGHTNINGPOM_GIT_USERNAME", job.username());
            builder.environment().put("LIGHTNINGPOM_GIT_PASSWORD", job.password());
        } else if (job.privateKey() != null && !job.privateKey().isEmpty()) {
            Path identity = BuildCredentials.writeIdentity(buildDir, job.privateKey(), helpers);
            // GIT_SSH_COMMAND is one string the shell splits, so the identity path is quoted: a build root
            // under a directory with a space in it is a configuration an operator may legitimately choose,
            // and unquoted it would hand ssh a different file name.
            builder.environment()
                    .put(
                            "GIT_SSH_COMMAND",
                            "ssh -i " + BuildProcesses.shellQuote(identity)
                                    + " -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new");
        }
    }
}
