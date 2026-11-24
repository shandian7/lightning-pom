package com.lightningpom.core.alert;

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

    Optional<AlertRule> find(TenantId tenant, UUID id);

    /** Enabled rules, the only rows an evaluation pass reads. */
    List<AlertRule> listEnabled(TenantId tenant);

    void create(AlertRule rule);

    void update(AlertRule rule);

    boolean delete(TenantId tenant, UUID id);

    /** True when a channel is named by at least one rule in the tenant; the channel delete guard. */
    boolean referencedByRules(TenantId tenant, UUID channelId);

    /** Applies only the silence stamp; the rest of the row does not move. */
    void silence(TenantId tenant, UUID id, Instant silentUntil, String updatedBy, Instant now);
}
