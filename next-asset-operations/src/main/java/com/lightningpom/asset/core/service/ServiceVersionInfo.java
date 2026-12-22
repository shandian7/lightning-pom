package com.lightningpom.asset.core.service;

import java.time.Instant;

/** Version number and creation/update audit fields of one service definition. */
public record ServiceVersionInfo(
        long version, String createdBy, Instant createdAt, String updatedBy, Instant updatedAt) {}
