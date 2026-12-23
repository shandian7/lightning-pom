package com.lightningpom.core.build;

/**
 * The terminals of a rollback, as the console reads them.
 *
 * <p>A rollback is an operator's explicit undo, and its outcome is per target: one machine may take its
 * old content back while another refuses. The batch terminal says how many took it back and how many did
 * not, the same way a release's own terminal says how many landed.
 */
public enum BuildReleaseRollbackStatus {

    /** The rollback is still running. */
    RUNNING,

    /** Every target took its files back. */
    SUCCEEDED,

    /** Some targets took their files back and some did not. */
    PARTIAL,

    /** No target took its files back. */
    FAILED;

    public boolean isTerminal() {
        return this != RUNNING;
    }
}
