package com.lightningpom.core.system;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.List;

/**
 * The tenant's usage picture, read from the event rows the platform already keeps.
 *
 * <p>Deliberately not a counter table: a materialised usage row would be a second truth about the same builds
 * and transfers. Every method here is scoped to the caller's tenant, and the window is the one asked for.
 */
public interface UsageStatsStore {

    UsageCounts counts(TenantId tenant);

    /** When each build was requested, at or after {@code from}. */
    List<Instant> buildsRequestedSince(TenantId tenant, Instant from);

    /** When each transfer was opened, at or after {@code from}. */
    List<Instant> transfersOpenedSince(TenantId tenant, Instant from);

    /** When each alert was evaluated, at or after {@code from}. */
    List<Instant> alertsEvaluatedSince(TenantId tenant, Instant from);

    /** The rows that exist now: live machines, scripts, builds, transfers and alert rules. */
    record UsageCounts(long agents, long scripts, long builds, long transfers, long alerts) {}
}
