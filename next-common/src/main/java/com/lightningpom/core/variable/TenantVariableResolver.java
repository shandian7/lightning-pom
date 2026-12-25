package com.lightningpom.core.variable;

import com.lightningpom.core.TenantId;
import java.util.Map;

/**
 * The tenant variables a run merges into its own values.
 *
 * <p>It is an interface rather than the stored implementation because two callers need two lifetimes: a run
 * asks once and receives plaintext, while tests and deployments without the feature answer an empty map without
 * reaching a store. {@link #NONE} is a real answer, not a null check at every call site.
 *
 * <p>Precedence is the caller's job, not this interface's: a run parameter with the same name must win, and the
 * only place that knows both maps is the run use case.
 */
public interface TenantVariableResolver {

    /** Every value the tenant declared, secrets already opened. Names follow the script placeholder rule. */
    Map<String, String> values(TenantId tenant);

    /** The deployment that has no tenant variables: every run executes exactly as it did before variables existed. */
    TenantVariableResolver NONE = tenant -> Map.of();
}
