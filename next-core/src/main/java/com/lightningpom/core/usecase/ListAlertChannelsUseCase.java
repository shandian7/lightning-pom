package com.lightningpom.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;

/** Lists the channels a tenant configured. The answer never carries the envelope. */
public final class ListAlertChannelsUseCase {

    public static final Action ACTION = Action.READ_ALERTS;

    private final AlertChannelStore channels;

    public ListAlertChannelsUseCase(AlertChannelStore channels) {
        this.channels = channels;
    }

    public PageResult<AlertChannel> page(Principal caller, TenantId tenant, PageRequest request) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        return channels.page(tenant, request);
    }
}
