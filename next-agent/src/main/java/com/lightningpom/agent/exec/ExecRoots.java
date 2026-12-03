package com.lightningpom.agent.exec;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The directories a command may run in, named by the operator on this machine.
 *
 * <p>This is the same idea as the file roots and deliberately a different thing. A file root says where the
 * agent may read and write; an execution root says where the agent may <em>be</em> when it runs something, which
 * needs two rules a file root does not have: the directory must belong to the agent's own user, and it must not
 * be writable by anyone else. A shared build directory that the operator really wants is possible, but it has to
 * be said so on that root rather than inferred.
 *
 * <p>They are configured separately because the two permissions answer different questions. Merging them would
 * give every file-transfer client the right to make the agent run in a directory, which is not what a file
 * transfer asks for.
 *
 * <p>Ids are what travels on the wire; the local paths never leave the agent. A machine with no execution root
 * has command execution in its <em>enforced</em> shape with nothing to run in, which is the honest answer for a
 * deployment that has not said where work may happen.
 */
public final class ExecRoots {

    private final Map<String, Path> roots;

    private ExecRoots(Map<String, Path> roots) {
        this.roots = Collections.unmodifiableMap(roots);
    }

    /**
     * Parses {@code id=/absolute/path,other=/another/path}.
     */
    public static ExecRoots parse(String spec) {
        Map<String, Path> roots = new LinkedHashMap<>();
        for (String entry : spec == null ? List.<String>of() : List.of(spec.split(","))) {
            String item = entry.trim();
            if (item.isEmpty()) {
                continue;
            }
            int separator = item.indexOf('=');
            if (separator < 1) {
                throw new IllegalArgumentException("execution root '" + item + "' is not id=/absolute/path");
            }
            String id = item.substring(0, separator).trim();
            Path path = Path.of(item.substring(separator + 1).trim());
            if (!path.isAbsolute()) {
                throw new IllegalArgumentException("execution root '" + id + "' must be an absolute path, got " + path);
            }
            if (roots.putIfAbsent(id, path) != null) {
                throw new IllegalArgumentException("execution root id '" + id + "' is configured twice");
            }
        }
        return new ExecRoots(roots);
    }

    public static ExecRoots disabled() {
        return parse("");
    }

    public boolean enabled() {
        return !roots.isEmpty();
    }

    public Set<String> rootIds() {
        return roots.keySet();
    }

    /**
     * @throws IllegalArgumentException when the id is not one this machine declared
     */
    public Path root(String rootId) {
        Path path = roots.get(rootId);
        if (path == null) {
            throw new IllegalArgumentException("execution root '" + rootId + "' is not configured on this machine");
        }
        return path;
    }

    /** Every declared root, for the check that an absolute path sits inside one of them. */
    public Map<String, Path> roots() {
        return roots;
    }
}
