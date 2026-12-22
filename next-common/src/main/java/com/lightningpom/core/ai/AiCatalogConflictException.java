package com.lightningpom.core.ai;

/** A uniqueness or referential-integrity conflict; mapped to 409. */
public final class AiCatalogConflictException extends RuntimeException {
    public AiCatalogConflictException(String message) {
        super(message);
    }

    public AiCatalogConflictException(String message, Throwable cause) {
        super(message, cause);
    }
}
