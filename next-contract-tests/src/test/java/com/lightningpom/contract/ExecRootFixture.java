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
package com.lightningpom.contract;

import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The execution roots a contract test's machine stands in for.
 *
 * <p>Protocol 2.0 removed the frame that let a sender name an absolute directory, so a command reaches a
 * machine only when that machine advertised {@code exec.policy} - local roots and an enforcing mode. A
 * client built without a policy therefore refuses every dispatch before it reaches the wire, which is the
 * behaviour these tests would otherwise trip over rather than test. The root is a real temporary directory:
 * the id is what travels, but a machine that declares a root it cannot resolve would make the advertisement
 * a lie.
 */
final class ExecRootFixture {

    private ExecRootFixture() {}

    /** An enforcing policy over one declared root, which is what advertises {@code exec.policy}. */
    static ExecutionPolicy enforcing() {
        Path root;
        try {
            root = Files.createTempDirectory("lp-contract-exec-root");
        } catch (IOException unwritable) {
            throw new IllegalStateException(
                    "the contract machine needs a directory to declare as its root", unwritable);
        }
        // The build owns the temp tree; nothing else removes it, and an empty directory costs nothing.
        root.toFile().deleteOnExit();
        return ExecutionPolicy.enforcing(ExecRoots.parse("work=" + root), ExecutionEnvironment.baseline());
    }
}
