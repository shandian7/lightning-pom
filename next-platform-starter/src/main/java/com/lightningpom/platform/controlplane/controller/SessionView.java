package com.lightningpom.platform.controlplane.controller;

import com.lightningpom.core.port.SessionRegistry;

public record SessionView(
        String id,
        String userId,
        String loginName,
        String displayName,
        long createdAtEpochMillis,
        long lastSeenAtEpochMillis) {

    static SessionView of(SessionRegistry.Session session) {
        return new SessionView(
                session.id().toString(),
                session.userId().toString(),
                session.loginName(),
                session.displayName(),
                session.createdAt().toEpochMilli(),
                session.lastSeenAt().toEpochMilli());
    }
}
