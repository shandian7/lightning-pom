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
package com.lightningpom.core;

import java.util.UUID;

/**
 * The one text-to-UUID step for an id a request carries.
 *
 * <p>The JDK's refusal quotes the text it could not read and names no concept: {@code Invalid UUID string: …}
 * tells a caller neither which id was meant nor what an id looks like, and it puts their text into the response.
 * The ids a route reads as text - tenant, agent, user, invitation, registry and pull - are read through here, so
 * their refusals share one shape, {@code <the thing> has to be a UUID}, which never echoes the offending value;
 * and it is the same {@link IllegalArgumentException} the HTTP advice already turns into a 400.
 *
 * <p>A boundary with a more specific refusal of its own keeps it: the session list's wording for a session id,
 * the placeholder name for a script secret, the terminal handshake's 404. This sentence is the default shape,
 * not a reason to flatten context away.
 *
 * <p>Null and blank are malformed here rather than a {@link NullPointerException}: a field that was not sent and
 * one that was sent wrong are the same caller mistake, and an NPE would answer the first one with a 500.
 *
 * <p>The value stays a {@link UUID}. Ids cross ports, columns and audit targets as UUID/String already, and a
 * wrapper type would be unwrapped again at every door - the defect this replaces is repeated, differently worded
 * parsing, not the absence of a wrapper.
 *
 * <p>Not every {@code UUID.fromString} in the tree is a caller boundary. A row read back from the database was
 * written by this code, so a malformed one is corruption rather than a request mistake; configuration fails the
 * start where an operator can see the property name; and a reader that may meet an old audit-target shape treats
 * it as "no name" instead of an error. Those keep their own parsing and their own handling on purpose.
 */
public final class Uuids {

    private Uuids() {}

    /** A tenant id, from a login or tenant-select body or a stored tenant column. */
    public static UUID tenant(String text) {
        return parse(text, "a tenant id");
    }

    /** A machine id, from a path segment, a form field or a stored agent column. */
    public static UUID agent(String text) {
        return parse(text, "an agent id");
    }

    /** A human account id, from a path segment, a body field or a principal. */
    public static UUID user(String text) {
        return parse(text, "a user id");
    }

    /** An invitation id, from a path segment. */
    public static UUID invitation(String text) {
        return parse(text, "an invitation id");
    }

    /** A docker-registry id, from a path segment. */
    public static UUID registry(String text) {
        return parse(text, "a registry id");
    }

    /** A notification channel id, from a path segment. */
    public static UUID alertChannel(String text) {
        return parse(text, "an alert channel id");
    }

    /** An alert rule id, from a path segment. */
    public static UUID alertRule(String text) {
        return parse(text, "an alert rule id");
    }

    /** One alert delivery id, from a path segment. */
    public static UUID alertDelivery(String text) {
        return parse(text, "an alert delivery id");
    }

    /** A pull id, from a path segment. */
    public static UUID pull(String text) {
        return parse(text, "a pull id");
    }

    /** A git-repository id, from a path segment. */
    public static UUID repository(String text) {
        return parse(text, "a repository id");
    }

    /** A build-release id, from a path segment. */
    public static UUID release(String text) {
        return parse(text, "a release id");
    }

    /** One target row of a build release, from a query parameter. */
    public static UUID releaseTarget(String text) {
        return parse(text, "a release target id");
    }

    /** An asynchronous command or script run id, from a poll path. */
    public static UUID commandRun(String text) {
        return parse(text, "a command run id");
    }

    /** A constant-service id, from a path segment. */
    public static UUID service(String text) {
        return parse(text, "a service id");
    }

    private static UUID parse(String text, String subject) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(subject + " has to be a UUID");
        }
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException _) {
            throw new IllegalArgumentException(subject + " has to be a UUID");
        }
    }
}
