package com.lightningpom.core.build;

/** No repository row under this id in the caller's tenant; the answer is the same 404 every absence gets. */
public class GitRepositoryNotFoundException extends IllegalStateException {
    public GitRepositoryNotFoundException(String message) {
        super(message);
    }
}
