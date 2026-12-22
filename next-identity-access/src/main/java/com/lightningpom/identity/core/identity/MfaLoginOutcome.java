package com.lightningpom.identity.core.identity;

/**
 * What the second-factor half of a sign-in answered.
 *
 * <p>Outside the use-case package because ArchUnit requires every operation there to name the caller first; an
 * enum's generated {@code values()} cannot, and moving the enum is the fix that keeps the rule intact.
 */
public enum MfaLoginOutcome {
    NOT_REQUIRED,
    OK,
    REQUIRED,
    INVALID,
    REPLAYED
}
