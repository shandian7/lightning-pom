package com.lightningpom.core.script;

/**
 * What a stored script's body means.
 *
 * <p>{@link #SHELL} is a POSIX shell program: the body is handed to {@code sh -c} after expansion, and every
 * substituted value is single-quoted so it stays one word.
 *
 * <p>{@link #ARGV} is a command vector: the body carries one argument per line, and the control plane decodes
 * it into argv and dispatches it without a shell. Spaces, quotes and semicolons inside an argument are then
 * data, not syntax. The vector shape is the reason this kind exists: a command template that never needs a
 * shell should not be given one.
 */
public enum ScriptKind {
    SHELL,
    ARGV
}
