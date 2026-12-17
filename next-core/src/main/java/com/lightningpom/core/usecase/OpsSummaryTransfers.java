package com.lightningpom.core.usecase;

/** Transfer/audit counts of one tenant operations summary. */
public record OpsSummaryTransfers(
        int inFlightTransfers,
        int cancelRequestedTransfers,
        int stalledInFlightTransfers,
        int expiredAbortInstructions,
        long auditGaps) {}
