package com.lightningpom.core.ai;

/** A missing AI catalog row; mapped to 404 NOT_FOUND. */
public final class AiCatalogException extends RuntimeException {
    public AiCatalogException(String message) {
        super(message);
    }
}
