package com.lightningpom.asset.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantRecord;
import com.lightningpom.core.identity.TenantStore;
import java.util.stream.Stream;

/** The tenant sweep behind the platform administrator's fleet reads (M15-10). */
final class FleetSweep {

    private FleetSweep() {}

    /**
     * Every tenant whose rows can exist. The standalone bootstrap owns agents, upgrades and an audit chain
     * without ever having a row in the tenant table - a status query on it answers active by definition -
     * so the roster alone would answer an empty fleet for the one deployment shape that has exactly one
     * tenant. The id is a constant, so the sweep cannot collide with a minted tenant.
     */
    static Stream<TenantId> sweep(TenantStore tenants) {
        return Stream.concat(
                        Stream.of(TenantId.STANDALONE),
                        tenants.listAll().stream().map(TenantRecord::id))
                .distinct();
    }
}
