package com.lightningpom.core.build;

/** The tenant already records a repository for this url; the url is the handle, so a second is a clash. */
public class GitRepositoryTakenException extends IllegalStateException {
    public GitRepositoryTakenException(String message) {
        super(message);
    }
}
