package com.lightningpom.core.identity;

public class LoginNameAlreadyTakenException extends RuntimeException {

    public LoginNameAlreadyTakenException(String loginName) {
        super("a user already answers to " + loginName);
    }

    /**
     * The same conflict with the sentence the caller needs next. Used by the invitation routes, where a taken
     * name does not mean "pick another" but "this person already has an account, grant it a role instead".
     */
    public LoginNameAlreadyTakenException(String loginName, String guidance) {
        super("a user already answers to " + loginName + "; " + guidance);
    }
}
