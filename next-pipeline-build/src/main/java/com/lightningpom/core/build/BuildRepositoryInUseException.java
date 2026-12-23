package com.lightningpom.core.build;

/**
 * A build configuration still names this repository. The row is a reference the config's run depends on,
 * so the delete answers as a conflict the operator can act on - re-point or delete the configuration first.
 */
public class BuildRepositoryInUseException extends IllegalStateException {
    public BuildRepositoryInUseException(String message) {
        super(message);
    }
}
