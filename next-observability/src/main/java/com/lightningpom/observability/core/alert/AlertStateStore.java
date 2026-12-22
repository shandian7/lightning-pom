package com.lightningpom.observability.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Current states per rule, and the event log those transitions produce. */
public interface AlertStateStore {

    List<AlertState> list(TenantId tenant, UUID ruleId);

    void upsert(AlertState state);

    /** Removes a resolved pair; an absent row is the OK state. */
    void delete(TenantId tenant, UUID ruleId, String targetKey);

    void append(AlertEvent event);

    /**
     * When the most recent FIRING event for this (rule, target) was evaluated, or empty when there is none.
     * The repeat notification needs an anchor that is not rewritten on every pass: {@code alert_state} is
     * upserted each tick, so its timestamps move, while the event log keeps the last time a notification was
     * actually due.
     */
    Optional<Instant> lastFiringEventAt(TenantId tenant, UUID ruleId, String targetKey);

    Optional<AlertEvent> findEvent(TenantId tenant, UUID id);

    /** Events newest first; {@code ruleId} null means every rule in the tenant. */
    PageResult<AlertEvent> pageEvents(TenantId tenant, UUID ruleId, PageRequest request);
}
