package com.lightningpom.system.core.system;

/** This build cannot snapshot the running database; the operator uses the documented dump instead. */
public class SystemBackupUnsupportedException extends RuntimeException {

    public SystemBackupUnsupportedException(String message) {
        super(message);
    }
}
