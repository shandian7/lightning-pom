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
package com.lightningpom.core.command;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.CommandExecutionSpec;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The one place a command's shape is decided.
 *
 * <p>Three things happen here and nowhere else: the argv is checked for the shape the agent will run, the
 * environment is either kept or dropped according to what the caller is entitled to, and the command is
 * given its id. The point is that a caller who is not entitled to choose an environment still gets the
 * command <em>run</em> - the overlay is dropped rather than the request refused, because refusing would
 * take away a power the caller does have.
 *
 * <p>The agent checks the environment again, and harder: this factory drops what the caller may not ask
 * for, while the agent refuses what no caller may ask for. Two layers with two jobs, neither replacing the
 * other.
 *
 * <p>There is one frame shape. An earlier protocol carried an absolute working directory chosen by the
 * sender; 2.0 removed it rather than leaving two ways to name a directory, so every command here is
 * addressed either to a root id the machine resolves or to no directory at all.
 */
public final class CommandSpecFactory {

    private CommandSpecFactory() {}

    /**
     * Builds the command a caller asked for, with the environment narrowed to what they may ask for.
     *
     * @param caller who is asking; their tenant decides which resources the command may name
     * @param argv the argument vector, handed to the operating system as such and never through a shell
     * @param rootId the execution root the command should run in; null when the definition has no directory,
     *     which runs in the agent's own working directory
     * @param relativePath the path inside that root; ignored when {@code rootId} is null
     * @param environment the variables the caller wants the child process to see
     * @param pathPrepend directories to put in front of the agent's own {@code PATH}
     * @param timeoutMillis how long the command may run
     * @param tenant the tenant the command runs in
     */
    public static Prepared build(
            Principal caller,
            List<String> argv,
            String rootId,
            String relativePath,
            Map<String, String> environment,
            List<String> pathPrepend,
            long timeoutMillis,
            com.lightningpom.core.TenantId tenant) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(argv, "argv");
        boolean mayChooseEnvironment = RoleBasedAuthorizer.allows(caller, Action.COMMAND_ENVIRONMENT, tenant);
        boolean dropped = !mayChooseEnvironment
                && ((environment != null && !environment.isEmpty()) || (pathPrepend != null && !pathPrepend.isEmpty()));
        Map<String, String> kept =
                mayChooseEnvironment ? (environment == null ? Map.of() : Map.copyOf(environment)) : Map.of();
        List<String> keptPath = mayChooseEnvironment && pathPrepend != null ? List.copyOf(pathPrepend) : List.of();
        return new Prepared(
                new CommandExecutionSpec(
                        UUID.randomUUID().toString(),
                        argv,
                        rootId,
                        relativePath,
                        timeoutMillis,
                        kept,
                        keptPath,
                        CommandExecutionSpec.DEFAULT_POLICY_ID),
                dropped);
    }

    /**
     * What a caller's request became: the frame the agent will receive, and whether an environment the caller
     * asked for was dropped because they lack {@code COMMAND_ENVIRONMENT}.
     */
    public record Prepared(CommandExecutionSpec spec, boolean environmentDropped) {}

    /**
     * The command a saved script declares.
     *
     * <p>Its environment is author-declared: it was validated and authorized when the script was saved under
     * {@code MANAGE_SCRIPTS}, so this method does not ask {@code COMMAND_ENVIRONMENT} again - the same
     * distinction a pipeline definition makes. The agent still hard-denies an injection name, which is the
     * layer a saved definition cannot talk its way past.
     *
     * <p>It names no execution root, because a script has no directory in its definition and inventing one here
     * would be a decision the machine should refuse rather than guess at. The agent sees no root, falls back to
     * its own working directory - exactly where the old frame ran it - and records that it did, so the run row
     * says "no proof" rather than claiming a boundary nobody chose.
     */
    public static CommandExecutionSpec buildScript(
            List<String> argv, Map<String, String> environment, long timeoutMillis) {
        Objects.requireNonNull(argv, "argv");
        return new CommandExecutionSpec(
                UUID.randomUUID().toString(),
                argv,
                null,
                null,
                timeoutMillis,
                environment == null ? Map.of() : Map.copyOf(environment),
                List.of(),
                null);
    }
}
