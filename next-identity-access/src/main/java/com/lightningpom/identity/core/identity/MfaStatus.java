package com.lightningpom.identity.core.identity;

/**
 * One account's MFA state as the console and the guard read it.
 *
 * <p>{@code pending} is not {@code enrolled}: a secret has been generated but no code has been proved yet. Login
 * treats it as unregistered so a half-finished enrollment can never satisfy the requirement.
 */
public record MfaStatus(boolean enrolled, boolean pending, boolean required) {

    public static final MfaStatus NONE = new MfaStatus(false, false, false);
}
