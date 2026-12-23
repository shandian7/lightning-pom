package com.lightningpom.core.identity;

/**
 * Whether a tenant appears on the pre-sign-in directory at all.
 *
 * <p>{@code PUBLIC} (the default for every existing row and every self-service founding) means the tenant is
 * listed by {@code GET /api/v1/login/tenants}. {@code HIDDEN} keeps it off that public list - the id is not
 * advertised to whoever walks up to the sign-in card - while sign-in itself still works for anyone who knows
 * the id, including through the {@code ?tenant=} link a deployment may hand out. It is a listing switch, not
 * an authentication control: membership is still what admits a caller, and only ever checked on the login
 * call.
 */
public enum TenantVisibility {
    PUBLIC,
    HIDDEN
}
