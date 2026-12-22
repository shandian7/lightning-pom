package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The tenant-scoped rule rows, with their owner and channel joins written together. */
public interface AlertRuleStore {

    PageResult<AlertRule> page(TenantId tenant, PageRequest request);

    /** Rule counts per severity and enabled state, in one tenant-scoped aggregate row. */
    Summary summary(TenantId tenant);

    Optional<AlertRule> find(TenantId tenant, UUID id);

    /** Enabled rules, the only rows an evaluation pass reads. */
    List<AlertRule> listEnabled(TenantId tenant);

    void create(AlertRule rule);

    void update(AlertRule rule);

    /**
     * Optimistic variant: writes only when the row still carries {@code expectedUpdatedAt}. A lost
     * update is refused instead of overwriting a concurrent edit.
     */
    default boolean updateIfUnchanged(AlertRule rule, Instant expectedUpdatedAt) {
        update(rule);
        return true;
    }

    boolean delete(TenantId tenant, UUID id);

    /** True when a channel is named by at least one rule in the tenant; the channel delete guard. */
    boolean referencedByRules(TenantId tenant, UUID channelId);

    /** Applies only the silence stamp; the rest of the row does not move. */
    void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now);

    /** Optimistic variant of {@link #silence}; refuses when the row moved since it was read. */
    default boolean silenceIfUnchanged(
            TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now, Instant expectedUpdatedAt) {
        silence(tenant, id, silentUntil, updatedBy, now);
        return true;
    }

    /**
     * The summary row every adapter must return, even for a tenant with no rules: the buckets are zero rather
     * than missing, so a caller never has to invent the difference between "no CRITICAL rules" and "no answer".
     */
    record Summary(int total, int enabled, int critical, int warning, int info) {}
}
