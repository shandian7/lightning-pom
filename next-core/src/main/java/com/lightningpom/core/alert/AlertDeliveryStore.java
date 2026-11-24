package com.lightningpom.core.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Pending, sent and dead deliveries. The evaluator's lease holder is the only writer. */
public interface AlertDeliveryStore {

    void create(AlertDelivery delivery);

    List<AlertDelivery> due(TenantId tenant, Instant now, int limit);

    Optional<AlertDelivery> find(TenantId tenant, UUID id);

    void update(AlertDelivery delivery);

    PageResult<AlertDelivery> page(TenantId tenant, PageRequest request);
}
