package com.lightningpom.core.terminal;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Closes the terminal sessions this instance holds for one asset, used when the asset is deleted. */
public interface TerminalSessionCloser {

    void closeAll(TenantId tenant, UUID assetId, String reason);

    /** Closes every terminal this instance holds for one tenant. */
    default void closeTenant(TenantId tenant, String reason) {}
}
