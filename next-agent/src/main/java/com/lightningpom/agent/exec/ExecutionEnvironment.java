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
package com.lightningpom.agent.exec;

import com.lightningpom.core.security.Digests;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * The environment a command runs with: a baseline this machine builds, and an overlay the peer may add to.
 *
 * <p>The baseline is <em>constructed</em>, never inherited. That single choice is what closes the leak: a
 * {@code ProcessBuilder} starts with a copy of the agent's own environment, so an inherited baseline hands the
 * child the enrollment code, the upgrade anchor path, proxy credentials and every other deployment secret the
 * agent holds. A child that starts from a list this class wrote down cannot see any of them.
 *
 * <p>The overlay is small, named, and closed by default. A name that is not a plain identifier is refused; a
 * name on the hard-forbidden list is refused; a name in the platform's own {@code LIGHTNINGPOM_} namespace is
 * refused; and the count and the total size are capped. One refusal ends the whole overlay rather than
 * dropping the offending entry, because a caller who is silently missing a variable cannot tell that from one
 * that was never set.
 *
 * <p>The forbidden list is grouped by <em>mechanism</em> rather than by name, because each entry is a different
 * way to run code the argv never mentions: a dynamic linker, a shell startup hook, a class path, a VCS
 * configuration, a shell variable. A list of sensitive names would be a different thing entirely - it would
 * catch a password in a variable and would not catch {@code LD_PRELOAD}, which is the case that matters.
 */
public final class ExecutionEnvironment {

    /** How many overlay entries a peer may add. */
    public static final int MAX_OVERLAY_ENTRIES = 64;

    /** How many bytes the whole overlay may occupy. */
    public static final int MAX_OVERLAY_BYTES = 8 * 1024;

    /** How long one value may be. */
    public static final int MAX_VALUE_CHARS = 4_096;

    /** The platform's own namespace. A peer may not set anything in it. */
    public static final String RESERVED_PREFIX = "LIGHTNINGPOM_";

    /**
     * The names a peer may never set, grouped by the mechanism each one abuses. Every entry is a way to make
     * the child do something the argument vector never said.
     */
    private static final Set<String> FORBIDDEN = Set.of(
            // Dynamic linking and loading.
            "LD_PRELOAD",
            "LD_LIBRARY_PATH",
            "LD_AUDIT",
            "LD_DEBUG",
            "LD_PROFILE",
            "DYLD_INSERT_LIBRARIES",
            "DYLD_LIBRARY_PATH",
            "DYLD_FRAMEWORK_PATH",
            // Interpreter startup hooks.
            "BASH_ENV",
            "ENV",
            "SHELLOPTS",
            "BASHOPTS",
            "PS4",
            "PROMPT_COMMAND",
            "PERL5OPT",
            "PYTHONSTARTUP",
            "RUBYOPT",
            "NODE_OPTIONS",
            "JAVA_TOOL_OPTIONS",
            "_JAVA_OPTIONS",
            "JDK_JAVA_OPTIONS",
            // Class path and module resolution.
            "CLASSPATH",
            "PYTHONPATH",
            "PYTHONHOME",
            "PERL5LIB",
            "RUBYLIB",
            "GEM_PATH",
            // Tool redirection.
            "GIT_CONFIG_GLOBAL",
            "GIT_CONFIG_SYSTEM",
            "GIT_CONFIG_COUNT",
            "GIT_EXEC_PATH",
            "GIT_SSH_COMMAND",
            "GIT_ASKPASS",
            "SSH_ASKPASS",
            "SSH_AUTH_SOCK",
            "SVN_SSH",
            // Shell behaviour.
            "IFS",
            "CDPATH",
            "GLOBIGNORE",
            // Runtime and library knobs.
            "GCONV_PATH",
            "LOCPATH",
            "GLIBC_TUNABLES");

    /**
     * The names the baseline owns. A peer may not set them, because the baseline is where the machine's own
     * decisions live: which loader runs the child, where the child's home is, and which temporary directory it
     * may write in.
     */
    private static final Set<String> BASELINE_OWNED =
            Set.of("PATH", "HOME", "USER", "LOGNAME", "SHELL", "LANG", "LC_ALL", "TZ", "TMPDIR", "TEMP", "TMP");

    private final Map<String, String> baseline;

    private ExecutionEnvironment(Map<String, String> baseline) {
        this.baseline = Map.copyOf(baseline);
    }

    /**
     * Builds the baseline from this machine's own environment, keeping only the names below.
     */
    public static ExecutionEnvironment baseline() {
        return baseline(System.getenv());
    }

    /**
     * Builds the baseline from a given environment. Exposed so a test can prove that a value the machine holds
     * under an unexpected name does not reach the child.
     */
    public static ExecutionEnvironment baseline(Map<String, String> machine) {
        Objects.requireNonNull(machine, "machine");
        Map<String, String> baseline = new LinkedHashMap<>();
        copy(machine, baseline, "PATH");
        copy(machine, baseline, "HOME");
        copy(machine, baseline, "USER");
        copy(machine, baseline, "LOGNAME");
        copy(machine, baseline, "LANG");
        copy(machine, baseline, "LC_ALL");
        copy(machine, baseline, "TZ");
        copy(machine, baseline, "TMPDIR");
        copy(machine, baseline, "TEMP");
        copy(machine, baseline, "TMP");
        // The shell is decided here rather than inherited, because a machine's SHELL may be a login shell
        // that reads a profile a peer can write.
        baseline.putIfAbsent("SHELL", "/bin/sh");
        baseline.putIfAbsent("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        return new ExecutionEnvironment(baseline);
    }

    private static void copy(Map<String, String> machine, Map<String, String> into, String name) {
        String value = machine.get(name);
        if (value != null && !value.isBlank()) {
            into.put(name, value);
        }
    }

    /** The names this machine gives a command, whatever the peer asks for. */
    public Map<String, String> baselineEnvironment() {
        return baseline;
    }

    /**
     * Installs an assembled environment on a builder: cleared first, then written, never extended.
     *
     * <p>This is the only place the agent calls {@link ProcessBuilder#environment()}. A {@code ProcessBuilder}
     * starts with a copy of this JVM's environment, so a caller that "added a variable" would also hand the
     * child the enrollment code and every proxy credential the agent holds. Keeping the clear-and-write here
     * means the leak cannot be reopened by a caller that only meant to add one name.
     */
    public static void install(ProcessBuilder builder, Map<String, String> environment) {
        builder.environment().clear();
        builder.environment().putAll(environment);
    }

    /**
     * The environment a command actually runs with: the baseline, plus the overlay the peer asked for and the
     * policy allows.
     *
     * @throws CommandRefusedException when the overlay names something the peer may not set
     */
    public Map<String, String> apply(Map<String, String> overlay) {
        return apply(overlay, true).environment();
    }

    /**
     * The V2 variant: an overlay plus directories to place in front of the baseline {@code PATH}.
     *
     * <p>{@code PATH} is baseline-owned, so a peer never sets it through the overlay; the only door is this
     * explicit list. Each entry is checked the way the baseline's own PATH is - an absolute path that is not
     * writable by other users - because a prepended directory is the first one the loader searches, and a
     * world-writable one in that position is a hijack even when the argv is on the allow list.
     */
    public Result apply(Map<String, String> overlay, List<String> pathPrepend, boolean enforce) {
        Result result = apply(overlay, enforce);
        if (pathPrepend == null || pathPrepend.isEmpty()) {
            return result;
        }
        Map<String, String> environment = new LinkedHashMap<>(result.environment());
        String current = environment.getOrDefault("PATH", "");
        StringBuilder combined = new StringBuilder();
        for (String entry : pathPrepend) {
            Path path;
            try {
                path = Path.of(entry);
            } catch (InvalidPathException bad) {
                CommandRefusedException refused =
                        new CommandRefusedException("EXEC_ENV_INVALID", "pathPrepend", "a prepend entry is not a path");
                if (enforce) {
                    throw refused;
                }
                continue;
            }
            if (!path.isAbsolute() || worldWritable(path)) {
                CommandRefusedException refused = new CommandRefusedException(
                        "EXEC_ENV_INVALID", "pathPrepend", "a prepend entry must be absolute and not world-writable");
                if (enforce) {
                    throw refused;
                }
                continue;
            }
            if (combined.length() > 0) {
                combined.append(File.pathSeparator);
            }
            combined.append(entry);
        }
        if (combined.length() > 0) {
            environment.put("PATH", combined + File.pathSeparator + current);
        }
        return new Result(environment, result.dropped());
    }

    /**
     * The shadow-mode variant: the same rules, but a refused entry is dropped instead of ending the command.
     *
     * <p>Shadow exists so a deployment can see what enforcing would break without breaking it. That only works
     * if the entries the policy dislikes are dropped rather than refused - but the environment is still narrowed
     * either way, because the leak it closes is not a behaviour anybody depends on.
     */
    public Result apply(Map<String, String> overlay, boolean enforce) {
        if (overlay == null || overlay.isEmpty()) {
            return new Result(baseline, List.of());
        }
        if (overlay.size() > MAX_OVERLAY_ENTRIES) {
            CommandRefusedException tooMany = new CommandRefusedException(
                    "EXEC_ENV_INVALID",
                    "environment",
                    "the command asked for " + overlay.size() + " environment variables, more than the "
                            + MAX_OVERLAY_ENTRIES + " this machine allows");
            if (enforce) {
                throw tooMany;
            }
        }
        int total = 0;
        Map<String, String> accepted = new TreeMap<>();
        List<String> dropped = new ArrayList<>();
        for (Map.Entry<String, String> entry : overlay.entrySet()) {
            String name = entry.getKey();
            String value = entry.getValue() == null ? "" : entry.getValue();
            CommandRefusedException refusal = refusalFor(name, value);
            if (refusal != null) {
                if (enforce) {
                    throw refusal;
                }
                dropped.add(name);
                continue;
            }
            total += name.length() + value.length();
            accepted.put(name, value);
        }
        if (total > MAX_OVERLAY_BYTES) {
            CommandRefusedException tooLarge = new CommandRefusedException(
                    "EXEC_ENV_INVALID",
                    "environment",
                    "the command asked for " + total + " bytes of environment, more than the " + MAX_OVERLAY_BYTES
                            + " this machine allows");
            if (enforce) {
                throw tooLarge;
            }
        }
        Map<String, String> result = new LinkedHashMap<>(baseline);
        result.putAll(accepted);
        return new Result(result, List.copyOf(dropped));
    }

    /**
     * The refusal an overlay entry earns, or null when the entry is allowed.
     */
    private static CommandRefusedException refusalFor(String name, String value) {
        if (name == null || name.isEmpty()) {
            return new CommandRefusedException(
                    "EXEC_ENV_INVALID", "environment", "an environment variable has no name");
        }
        if (name.length() > 128) {
            return new CommandRefusedException(
                    "EXEC_ENV_INVALID", name, "the environment variable name is longer than 128 characters");
        }
        for (int index = 0; index < name.length(); index++) {
            char character = name.charAt(index);
            boolean allowed = (character >= 'A' && character <= 'Z')
                    || (character >= 'a' && character <= 'z')
                    || (character >= '0' && character <= '9')
                    || character == '_';
            if (!allowed) {
                return new CommandRefusedException(
                        "EXEC_ENV_INVALID",
                        name,
                        "the environment variable name '" + name + "' is not a plain identifier");
            }
        }
        String upper = name.toUpperCase(Locale.ROOT);
        if (upper.startsWith(RESERVED_PREFIX)) {
            return new CommandRefusedException(
                    "EXEC_ENV_RESERVED",
                    name,
                    "the command asked for " + name + ", which is in the platform's own namespace");
        }
        if (FORBIDDEN.contains(upper)) {
            return new CommandRefusedException(
                    "EXEC_ENV_FORBIDDEN",
                    name,
                    "the command asked for " + name + ", which this machine does not let a caller set");
        }
        if (BASELINE_OWNED.contains(upper)) {
            return new CommandRefusedException(
                    "EXEC_ENV_RESERVED", name, "the command asked for " + name + ", which this machine sets itself");
        }
        if (value.indexOf('\0') >= 0) {
            return new CommandRefusedException("EXEC_ENV_INVALID", name, "the value of " + name + " contains NUL");
        }
        if (value.length() > MAX_VALUE_CHARS) {
            return new CommandRefusedException(
                    "EXEC_ENV_INVALID",
                    name,
                    "the value of " + name + " is longer than " + MAX_VALUE_CHARS + " characters");
        }
        return null;
    }

    /**
     * A fingerprint of the environment a command ran with: the names and the values, hashed. The digest is
     * what may be recorded - it answers "did the same command run with a different environment" without
     * keeping the values themselves, which are the part a peer controls and the part an audit must not keep.
     */
    public static String digest(Map<String, String> environment) {
        StringBuilder canonical = new StringBuilder();
        new TreeMap<>(environment)
                .forEach((name, value) -> canonical
                        .append(name)
                        .append('\0')
                        .append(value == null ? "" : value)
                        .append('\0'));
        return Digests.sha256Hex(canonical.toString());
    }

    private static boolean worldWritable(Path path) {
        try {
            Object mode = Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS);
            if (mode instanceof Integer permissions) {
                return (permissions & 022) != 0;
            }
        } catch (IOException | UnsupportedOperationException | SecurityException notPosix) {
            return false;
        }
        return false;
    }

    /** What the environment a command ran with ended up being, and what was dropped to get there. */
    public record Result(Map<String, String> environment, List<String> dropped) {
        public Result {
            environment = Map.copyOf(environment);
            dropped = List.copyOf(dropped);
        }
    }
}
