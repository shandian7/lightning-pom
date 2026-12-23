package com.lightningpom.identity.client;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.variable.TenantVariable;
import java.time.Instant;

/**
 * The tenant's environment variables, as the system-config service owns them.
 *
 * <p>The console's routes stay in identity; every read and write crosses through this port so the owning
 * service authorizes, seals and audits the row exactly once.
 */
public interface TenantVariableClient {

    /** One page of variable metadata, names only; a value never travels back to the console. */
    PageResult<TenantVariable> page(Principal caller, PageRequest request);

    /** Declares or replaces one variable. */
    TenantVariable set(Principal caller, String key, String value, boolean secret, Instant now);

    /** Removes one variable; the answer says whether there was one to remove. */
    boolean delete(Principal caller, String key, Instant now);
}
