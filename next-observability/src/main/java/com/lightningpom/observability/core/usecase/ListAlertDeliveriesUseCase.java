package com.lightningpom.observability.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.observability.core.alert.AlertDelivery;
import com.lightningpom.observability.core.alert.AlertDeliveryStore;

/** Lists deliveries; a read, so no audit row. */
public final class ListAlertDeliveriesUseCase {

    public static final Action ACTION = Action.READ_ALERTS;

    private final AlertDeliveryStore deliveries;

    public ListAlertDeliveriesUseCase(AlertDeliveryStore deliveries) {
        this.deliveries = deliveries;
    }

    public PageResult<AlertDelivery> page(Principal caller, TenantId tenant, PageRequest request) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return deliveries.page(tenant, request);
    }
}
