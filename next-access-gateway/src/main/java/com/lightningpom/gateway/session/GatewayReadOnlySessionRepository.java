/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.gateway.session;

import org.springframework.session.Session;
import org.springframework.session.SessionRepository;

/**
 * Makes this process's copy of the shared session store read-only.
 *
 * <p>Every browser request crosses the access gateway, and several of them cross identity, so two processes hold
 * the same row: this one loaded it at the start of the hop, the owner loaded it too. Spring Session's JDBC store
 * rewrites the whole row when the request ends - including {@code SESSION_ID} from the copy it cached - so whoever
 * commits last wins. When identity signs someone in it re-keys that row (session fixation defence); a stale copy
 * here committing afterwards puts the old id back while the browser holds the new one, and the next request finds
 * nothing. Signing in straight against identity proves it: there the row is keyed by the rotated id.
 *
 * <p>The edge answers no question that needs the session written - it authenticates by reading, validates CSRF by
 * reading, and mints nothing - so {@code save} is deliberately dropped rather than made to race. The owner keeps
 * writing, exactly as before; the only session this wrapper would have persisted is one this process invented, and
 * the forwarded answer already carries the owner's own cookie.
 */
public final class GatewayReadOnlySessionRepository implements SessionRepository<Session> {

    private final SessionRepository<?> delegate;

    public GatewayReadOnlySessionRepository(SessionRepository<?> delegate) {
        this.delegate = delegate;
    }

    @Override
    public Session createSession() {
        // Never saved, so the object lives for this hop only; the owner's own cookie is what the browser keeps.
        return (Session) delegate.createSession();
    }

    @Override
    public void save(Session session) {
        // Intentionally empty: the edge reads the shared session and never rewrites it. See the class comment.
    }

    @Override
    public Session findById(String id) {
        return (Session) delegate.findById(id);
    }

    @Override
    public void deleteById(String id) {
        delegate.deleteById(id);
    }
}
