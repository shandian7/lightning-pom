package com.lightningpom.system.core.system;

/** The deployment has not configured the backup key, so the feature is unavailable rather than broken. */
public class SystemBackupUnavailableException extends RuntimeException {

    public SystemBackupUnavailableException(String message) {
        super(message);
    }
}
