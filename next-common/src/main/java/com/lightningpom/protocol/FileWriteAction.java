package com.lightningpom.protocol;

/** The write half of agent file management. Every action is explicit; there is no arbitrary shell. */
public enum FileWriteAction {
    WRITE_TEXT,
    MKDIR,
    RENAME,
    DELETE,
    CHMOD
}
