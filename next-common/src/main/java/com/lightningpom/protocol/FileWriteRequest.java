package com.lightningpom.protocol;

import java.util.Objects;

/**
 * Frame 80: one bounded write on the agent's exposed roots (M15-9). The request names no absolute path, and
 * the agent decides whether the target is inside a root before touching the disk.
 */
public record FileWriteRequest(
        String requestId,
        FileWriteAction action,
        String rootId,
        String path,
        String targetPath,
        String content,
        String mode) {

    public static final int MAX_PATH_CHARS = 1_024;
    public static final int MAX_CONTENT_CHARS = 262_144;

    public FileWriteRequest {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
            throw new IllegalArgumentException("requestId is required and bounded");
        }
        WireText.requireNoControl(requestId, "requestId");
        Objects.requireNonNull(action, "action");
        if (rootId == null || rootId.isBlank() || rootId.length() > 64) {
            throw new IllegalArgumentException("rootId is required and bounded");
        }
        WireText.requireNoControl(rootId, "rootId");
        path = path == null ? "" : path;
        if (path.length() > MAX_PATH_CHARS) {
            throw new IllegalArgumentException("path is too long");
        }
        WireText.requireNoControl(path, "path");
        targetPath = targetPath == null ? "" : targetPath;
        if (targetPath.length() > MAX_PATH_CHARS) {
            throw new IllegalArgumentException("targetPath is too long");
        }
        WireText.requireNoControl(targetPath, "targetPath");
        switch (action) {
            case WRITE_TEXT -> {
                if (path.isBlank()) {
                    throw new IllegalArgumentException("a text write needs a file path");
                }
                if (content == null || content.length() > MAX_CONTENT_CHARS) {
                    throw new IllegalArgumentException("content is required and bounded");
                }
                WireText.requireWellFormed(content, "content");
            }
            case MKDIR, DELETE -> {
                if (path.isBlank()) {
                    throw new IllegalArgumentException("this action needs a path");
                }
            }
            case RENAME -> {
                if (path.isBlank() || targetPath.isBlank()) {
                    throw new IllegalArgumentException("a rename needs a source and a target");
                }
            }
            case CHMOD -> {
                if (path.isBlank() || mode == null || !mode.matches("[0-7]{3,4}")) {
                    throw new IllegalArgumentException("a chmod needs a path and an octal mode");
                }
            }
        }
    }

    public static FileWriteRequest writeText(String requestId, String rootId, String path, String content) {
        return new FileWriteRequest(requestId, FileWriteAction.WRITE_TEXT, rootId, path, null, content, null);
    }

    public static FileWriteRequest mkdir(String requestId, String rootId, String path) {
        return new FileWriteRequest(requestId, FileWriteAction.MKDIR, rootId, path, null, null, null);
    }

    public static FileWriteRequest rename(String requestId, String rootId, String path, String targetPath) {
        return new FileWriteRequest(requestId, FileWriteAction.RENAME, rootId, path, targetPath, null, null);
    }

    public static FileWriteRequest delete(String requestId, String rootId, String path) {
        return new FileWriteRequest(requestId, FileWriteAction.DELETE, rootId, path, null, null, null);
    }

    public static FileWriteRequest chmod(String requestId, String rootId, String path, String mode) {
        return new FileWriteRequest(requestId, FileWriteAction.CHMOD, rootId, path, null, null, mode);
    }
}
