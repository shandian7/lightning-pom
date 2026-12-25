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
import java.util.Map;

/**
 * A command addressed to a directory the agent declared locally - the only dispatch shape on the wire.
 *
 * <p>An earlier frame carried an absolute working directory chosen by the sender, which a control plane cannot
 * judge: the meaning of a path exists only on the target machine. This record replaces that path with a root id
 * and a relative path, so the agent resolves both against its own {@code --execRoots}. A peer can name a root;
 * it cannot name where that root is, and it cannot climb out of it.
 *
 * <p>A command may also carry no root at all: a saved script has no directory in its definition, and inventing one
 * here would be a decision the machine should refuse rather than guess at. Such a spec runs in the agent's own
 * working directory, exactly where the old frame ran it, and the result records {@code cwdRootId=null} so the run
 * row says "no proof" instead of claiming a boundary nobody chose. Root containment is a property of a rooted
 * request; a root-less one is the documented exception, not a silent bypass.
 *
 * <p>{@code argv} is still an argument vector, never a shell string, for the same reason as in the old frame.
 * {@code environment} passes the same {@link EnvironmentPolicy} check as every other environment the platform
 * sends, and the agent applies its own stricter, locally owned rules on top. {@code pathPrepend} is kept apart
 * from the environment because {@code PATH} is owned by the agent's baseline: a peer may put a vetted directory
 * in front of it, but may never replace it wholesale.
 *
 * <p>{@code policyId} names the rulebook the sender believed it was using. The agent records it in the result
 * so a later reader can tell which policy an execution ran under; it does not trust the value to widen anything.
 */
public record CommandExecutionSpec(
        String commandId,
        List<String> argv,
        String rootId,
        String relativePath,
        long timeoutMillis,
        Map<String, String> environment,
        List<String> pathPrepend,
        String policyId) {

    public static final String DEFAULT_POLICY_ID = "exec-policy/1";
    private static final int MAX_PATH_PREPEND_ENTRIES = 16;
    private static final int MAX_PATH_CHARS = 4096;

    public CommandExecutionSpec {
        argv = argv == null ? List.of() : List.copyOf(argv);
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        pathPrepend = pathPrepend == null ? List.of() : List.copyOf(pathPrepend);
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId is required");
        }
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("argv must contain at least the executable");
        }
        for (String argument : argv) {
            if (argument == null || argument.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("argv must contain neither null nor NUL");
            }
        }
        if (rootId != null && rootId.isBlank()) {
            throw new IllegalArgumentException("rootId must be either absent or a declared root id");
        }
        if (relativePath != null && relativePath.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("relativePath must not contain NUL");
        }
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        environment = EnvironmentPolicy.checked(environment);
        if (pathPrepend.size() > MAX_PATH_PREPEND_ENTRIES) {
            throw new IllegalArgumentException(
                    "pathPrepend must have at most " + MAX_PATH_PREPEND_ENTRIES + " entries");
        }
        for (String entry : pathPrepend) {
            if (entry == null || entry.isBlank() || entry.length() > MAX_PATH_CHARS || entry.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("each pathPrepend entry must be a bounded, non-blank path");
            }
        }
        policyId = policyId == null || policyId.isBlank() ? DEFAULT_POLICY_ID : policyId.trim();
    }
}
