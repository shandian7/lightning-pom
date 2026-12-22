package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelStore;
import java.util.List;
import java.util.UUID;

/**
 * The cross-row checks a rule needs before it is written: every owner is a member of this tenant and every
 * channel is one of its rows. Kept one class so create and update cannot drift into two answers.
 */
public final class AlertRuleOwners {

    private final AlertRuleMembership members;
    private final AlertChannelStore channels;

    public AlertRuleOwners(AlertRuleMembership members, AlertChannelStore channels) {
        this.members = members;
        this.channels = channels;
    }

    /** The values a create or update carries; the record keeps the parameter type tied to its type. */
    public record Values(
            AlertRuleParams params,
            int repeatMinutes,
            int resolveAfterClean,
            List<UUID> ownerIds,
            List<UUID> channelIds) {}

    public void require(TenantId tenant, List<UUID> ownerIds, List<UUID> channelIds) {
        if (ownerIds == null || ownerIds.isEmpty()) {
            throw new IllegalArgumentException("a rule needs at least one owner");
        }
        if (channelIds == null || channelIds.isEmpty()) {
            throw new IllegalArgumentException("a rule needs at least one channel");
        }
        long distinctOwners = ownerIds.stream().distinct().count();
        if (members.membersAmong(tenant, ownerIds).size() != distinctOwners) {
            throw new IllegalArgumentException("every owner of a rule must be a member of this tenant");
        }
        for (UUID channelId : channelIds.stream().distinct().toList()) {
            AlertChannel channel = channels.find(tenant, channelId)
                    .orElseThrow(
                            () -> new IllegalArgumentException("a rule names a channel this tenant does not have"));
            if (!channel.enabled()) {
                throw new IllegalArgumentException("a rule cannot name a disabled channel");
            }
        }
    }
}
