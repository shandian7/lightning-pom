package com.lightningpom.core.audit;

/**
 * The chain's verbs that more than one core package has to name the same way.
 *
 * <p>An action constant normally belongs to the class that appends its row, and that is still where the
 * vocabulary is read from: {@code BindOidcIdentityUseCase} keeps declaring both verbs below for its own
 * callers. The sign-in resolver writes the binding row too, though, and it lives in
 * {@code com.lightningpom.core.identity}. Importing that use case only to borrow a string made identity
 * depend on usecase - the cycle {@code no_cycles_between_core_subpackages} now refuses - so the value
 * lives here, in the audit vocabulary both sides already import, and the writer re-exports it under the
 * name its callers have always used.
 */
public final class AuditActions {

    /** A verified external subject was bound to an existing local account by the automatic sign-in path. */
    public static final String OIDC_BIND = "identity.oidc.bind";

    /** An OWNER removed an external identity from an account. */
    public static final String OIDC_UNBIND = "identity.oidc.unbind";

    private AuditActions() {}
}
