package com.lightningpom.protocol;

import java.util.List;

/**
 * Frame 79: one answer to a {@link FileManageRequest} (M15-6). A refusal is an answer with a code and a reason,
 * not a dropped frame; the control plane maps it to the file error vocabulary it already has.
 *
 * <p>{@code binary} means the preview refused to decode the file as UTF-8 text. The size is still answered,
 * so the operator knows what is there without downloading it.
 *
 * <p>{@code truncated} means the answer stopped early: a preview cut at its byte ceiling, or a directory
 * longer than the listing window. For a listing it says the directory held more names than were returned,
 * which is the difference between a directory that has five files and one that has five hundred.
 */
public record FileManageResult(
        String requestId,
        boolean accepted,
        ErrorCode code,
        String reason,
        List<FileEntry> entries,
        String text,
        long sizeBytes,
        boolean truncated,
        boolean binary) {

    public static final int MAX_ENTRIES = FileManageRequest.MAX_LIST_ENTRIES;
    public static final int MAX_TEXT_CHARS = FileManageRequest.MAX_TEXT_BYTES;
    public static final int MAX_REASON_CHARS = 512;

    public FileManageResult {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("requestId is required");
        }
        entries = entries == null ? List.of() : List.copyOf(entries);
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("too many file entries");
        }
        if (!accepted) {
            if (code == null) {
                throw new IllegalArgumentException("a refusal needs a code");
            }
            if (reason != null) {
                if (reason.length() > MAX_REASON_CHARS) {
                    throw new IllegalArgumentException("a refusal reason is bounded");
                }
                WireText.requireNoControl(reason, "reason");
            }
        } else if (code != null) {
            throw new IllegalArgumentException("an accepted answer carries no error code");
        }
        if (text != null) {
            if (text.length() > MAX_TEXT_CHARS) {
                throw new IllegalArgumentException("text preview is too long");
            }
            WireText.requireWellFormed(text, "text");
        }
        if (sizeBytes < 0) {
            throw new IllegalArgumentException("sizeBytes cannot be negative");
        }
    }

    public static FileManageResult accepted(
            String requestId, List<FileEntry> entries, String text, long sizeBytes, boolean truncated, boolean binary) {
        return new FileManageResult(requestId, true, null, null, entries, text, sizeBytes, truncated, binary);
    }

    public static FileManageResult refused(String requestId, ErrorCode code, String reason) {
        return new FileManageResult(requestId, false, code, reason, List.of(), null, 0, false, false);
    }
}
