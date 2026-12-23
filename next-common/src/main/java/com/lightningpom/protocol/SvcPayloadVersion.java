package com.lightningpom.protocol;

/** Version and probe of one service definition payload. */
public record SvcPayloadVersion(long version, ServiceProbe probe) {}
