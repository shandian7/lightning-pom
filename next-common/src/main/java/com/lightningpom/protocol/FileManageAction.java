package com.lightningpom.protocol;

/**
 * The read-only half of agent file management (M15-6). {@link #ROOTS} names the roots the agent exposes,
 * {@link #LIST} lists one directory, and {@link #READ_TEXT} reads a bounded text preview. Writes are a
 * separate slice (M15-9): one frame family that could write would make the read-only promise impossible to
 * state.
 */
public enum FileManageAction {
    ROOTS,
    LIST,
    READ_TEXT
}
