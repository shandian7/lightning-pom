package com.lightningpom.core.command;

import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.protocol.CommandDispatch;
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
 */
public final class CommandSpecFactory {

    private CommandSpecFactory() {}

    /**
     * Builds the command a caller asked for, with the environment narrowed to what they may ask for.
     *
     * @param caller who is asking; their tenant decides which resources the command may name
     * @param argv the argument vector, handed to the operating system as such and never through a shell
     * @param workingDirectory the directory the command should run in; empty means the agent's own
     * @param environment the variables the caller wants the child process to see
     * @param timeoutMillis how long the command may run
     * @param tenant the tenant the command runs in
     */
    public static Prepared build(
            Principal caller,
            java.util.List<String> argv,
            String workingDirectory,
            Map<String, String> environment,
            long timeoutMillis,
            com.lightningpom.core.TenantId tenant) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(argv, "argv");
        boolean mayChooseEnvironment = RoleBasedAuthorizer.allows(caller, Action.COMMAND_ENVIRONMENT, tenant);
        boolean dropped = !mayChooseEnvironment && environment != null && !environment.isEmpty();
        Map<String, String> kept =
                mayChooseEnvironment ? (environment == null ? Map.of() : Map.copyOf(environment)) : Map.of();
        return new Prepared(
                new CommandDispatch(UUID.randomUUID().toString(), argv, workingDirectory, timeoutMillis, kept),
                null,
                dropped);
    }

    /**
     * What a caller's request became: the frame the agent will receive, and whether an environment the caller
     * asked for was dropped because they lack {@code COMMAND_ENVIRONMENT}. At most one of {@code command} and
     * {@code spec} is non-null; the pair makes the decision visible to the run row and the audit without making
     * every caller unpack a sealed hierarchy.
     */
    public record Prepared(
            CommandDispatch command, com.lightningpom.protocol.CommandExecutionSpec spec, boolean environmentDropped) {
        public Prepared {
            if ((command == null) == (spec == null)) {
                throw new IllegalArgumentException("exactly one dispatch shape is required");
            }
        }
    }

    /**
     * The V2 shape: a root id and a relative path instead of an absolute directory the agent has to guess at.
     *
     * <p>Same environment entitlement rule as the legacy form - a caller without {@code COMMAND_ENVIRONMENT}
     * still runs the command, with the overlay dropped rather than the whole request refused. The root id is
     * not resolved here: this machine does not know which directories a remote agent declared, and guessing
     * from the path would recreate the very ambiguity the V2 frame exists to remove. The agent resolves the
     * id against its own configuration and refuses one it does not have.
     */
    public static Prepared buildV2(
            Principal caller,
            java.util.List<String> argv,
            String rootId,
            String relativePath,
            Map<String, String> environment,
            java.util.List<String> pathPrepend,
            long timeoutMillis,
            com.lightningpom.core.TenantId tenant) {
        Objects.requireNonNull(caller, "caller");
        Objects.requireNonNull(argv, "argv");
        boolean mayChooseEnvironment = RoleBasedAuthorizer.allows(caller, Action.COMMAND_ENVIRONMENT, tenant);
        boolean dropped = !mayChooseEnvironment
                && ((environment != null && !environment.isEmpty()) || (pathPrepend != null && !pathPrepend.isEmpty()));
        Map<String, String> kept =
                mayChooseEnvironment ? (environment == null ? Map.of() : Map.copyOf(environment)) : Map.of();
        java.util.List<String> keptPath =
                mayChooseEnvironment && pathPrepend != null ? java.util.List.copyOf(pathPrepend) : java.util.List.of();
        return new Prepared(
                null,
                new com.lightningpom.protocol.CommandExecutionSpec(
                        UUID.randomUUID().toString(),
                        argv,
                        rootId,
                        relativePath,
                        timeoutMillis,
                        kept,
                        keptPath,
                        com.lightningpom.protocol.CommandExecutionSpec.DEFAULT_POLICY_ID),
                dropped);
    }

    /**
     * The command a saved script declares.
     *
     * <p>Its environment is author-declared: it was validated and authorized when the script was saved under
     * {@code MANAGE_SCRIPTS}, so this method does not ask {@code COMMAND_ENVIRONMENT} again - the same
     * distinction a pipeline definition makes. The agent still hard-denies an injection name, which is the
     * layer a saved definition cannot talk its way past.
     *
     * <p>It exists so {@code RunScriptUseCase} does not construct a dispatch of its own: one factory is what
     * makes the shape rule enforceable, and an architecture test refuses a {@code new CommandDispatch}
     * anywhere else.
     */
    public static CommandDispatch buildDeclared(
            java.util.List<String> argv, String workingDirectory, Map<String, String> environment, long timeoutMillis) {
        Objects.requireNonNull(argv, "argv");
        return new CommandDispatch(
                UUID.randomUUID().toString(),
                argv,
                workingDirectory,
                timeoutMillis,
                environment == null ? Map.of() : Map.copyOf(environment));
    }
}
