package com.lightningpom.identity.core.identity;

/**
 * Too many wrong second-factor codes from one source. Kept apart from an invalid code so the client can stop
 * prompting rather than telling the person their current code is wrong.
 */
public final class MfaVerifyThrottledException extends RuntimeException {

    public MfaVerifyThrottledException() {
        super("too many second-factor attempts from this source; wait before trying again");
    }
}
