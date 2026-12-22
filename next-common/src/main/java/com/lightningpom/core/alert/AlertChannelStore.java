package com.lightningpom.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.util.Optional;
import java.util.UUID;

/** The tenant-scoped channel rows. Names are unique per tenant; a changed config replaces the whole row. */
public interface AlertChannelStore {

    /** @param query a name fragment to match, or null for the unfiltered page */
    PageResult<AlertChannel> page(TenantId tenant, String query, PageRequest request);

    Optional<AlertChannel> find(TenantId tenant, UUID id);

    void create(AlertChannel channel);

    void update(AlertChannel channel);

    boolean delete(TenantId tenant, UUID id);
}
