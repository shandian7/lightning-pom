package com.lightningpom.core.enroll;

/**
 * The presented code is not one this control plane will act on: unknown, expired, or already spent.
 *
 * <p>Those three are deliberately one answer. A machine holding a code cannot tell whether it used it twice or
 * whether it was never valid, and telling it would turn this endpoint into a way to enumerate which codes have
 * been redeemed. The caller's own reason is logged, never returned.
 */
public class EnrollmentCodeRejectedException extends RuntimeException {

    public EnrollmentCodeRejectedException(String reason) {
        super(reason);
    }
}
