package com.lightningpom.asset.core.asset;

/**
 * An extraction that began uploading and then failed. Remote files already written cannot be rolled back, so
 * the count of completed files travels with the failure instead of the platform pretending the operation was
 * atomic. The audit detail reports it; the caller still sees the ordinary refusal.
 */
public final class AssetFilePartialOperationException extends RuntimeException {

    private final int completed;

    public AssetFilePartialOperationException(int completed, Throwable cause) {
        super(completed + " file(s) were already written before the operation failed", cause);
        this.completed = completed;
    }

    /** Files that had been uploaded when the failure happened. */
    public int completed() {
        return completed;
    }
}
