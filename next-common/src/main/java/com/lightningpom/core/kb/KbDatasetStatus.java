package com.lightningpom.core.kb;

/** Lifecycle of a tenant-owned knowledge dataset. Archived datasets stay queryable only by administrators. */
public enum KbDatasetStatus {
    ACTIVE,
    ARCHIVED
}
