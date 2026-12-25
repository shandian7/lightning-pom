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
package com.lightningpom.core.audit;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one place an audit detail is built or admitted.
 *
 * <p>Before this class each use case concatenated its own {@code key=value} string. The chain is append-only
 * evidence an operator reads by filtering on keys, so a free-text sentence or a new invented key was not a
 * style problem: it was a row whose meaning depended on whoever wrote the concatenation. The whitelist below
 * is the vocabulary the reader is promised; a new key is a code change here, not an accident in one use case.
 *
 * <p>{@link #of} builds a detail from pairs and truncates it to the column's ceiling. {@link #checked} admits
 * a detail that a caller already composed (the outcome fragments the transfer use cases carry around) and
 * refuses one that does not start with a whitelisted key. Values stay free-form: {@code reason=} is operator
 * text and has always been so, but it can no longer be the <em>whole</em> detail.
 *
 * <p>The whitelist deliberately has no generic names such as {@code detail} or {@code note}: a key that can
 * hold anything is the free-text hole this class exists to close.
 */
public final class AuditDetails {

    private static final Set<String> KEYS = Set.of(
            "actor",
            "actions",
            "agent",
            "attempt",
            "datasetId",
            "datasets",
            "definitionId",
            "definitionVersion",
            "downstreamDefinitionId",
            "enabled",
            "agentId",
            "alreadyRevoked",
            "argv",
            "argvRedacted",
            "auth",
            "bodyChars",
            "branch",
            "bytes",
            "callIndex",
            "chars",
            "chainId",
            "clientId",
            "clientIp",
            "code",
            "commandId",
            "container",
            "count",
            "counterpartyTenantId",
            "digest",
            "direction",
            "durationSeconds",
            "exit",
            "expiresAt",
            "expiresAtEpochMillis",
            "grantId",
            "files",
            "fingerprint",
            "force",
            "format",
            "founder",
            "from",
            "host",
            "image",
            "issuer",
            // Cross-tenant invite redemption records both sides of one event; the two user ids are what
            // lets an operator on either side see who offered and who accepted the code.
            "issuerUserId",
            "redeemerUserId",
            "kind",
            "mfa",
            "millis",
            "mode",
            "model",
            "modelId",
            "modelRounds",
            "toolCalls",
            "toolFailures",
            "cancelled",
            "serverId",
            "toolId",
            "definitionSha256",
            "riskClass",
            "decision",
            "headersChanged",
            "urlChanged",
            "enabledChanged",
            "timeoutChanged",
            "provider",
            "providerId",
            "category",
            "name",
            "outcome",
            "onBusy",
            "onStatus",
            "outputIncomplete",
            "passwordRotation",
            "path",
            "pipelineRunId",
            "port",
            "reason",
            "registry",
            "removed",
            "result",
            "service",
            "serviceId",
            "sessionTenant",
            "replace",
            "resumed",
            "role",
            "roles",
            "root",
            "runId",
            "runNo",
            "scriptId",
            "stageKey",
            "stageRunId",
            "secrets",
            "sha256",
            "simulationId",
            "signedOut",
            "size",
            "sizeBytes",
            "source",
            "state",
            "status",
            "visibility",
            "stderrBytes",
            "still_holds",
            "stdoutBytes",
            "repository",
            "subject",
            "url",
            "userAgent",
            "timedOut",
            "templateId",
            "to",
            "tool",
            "toolCount",
            "added",
            "changed",
            "missing",
            "transport",
            "triggerId",
            "upgrade",
            "upstreamDefinitionId",
            "truncated",
            "username",
            "variable",
            "variables",
            "secret",
            "version",
            "via",
            "menus",
            "members",
            // Whether a cancellation confirmation arrived after the run was already written off. A late ACK
            // keeps the terminal verdict, so the audit line has to say the answer was late rather than imply
            // the run was cancelled by it.
            "late",
            "node",
            "availability",
            "scopes",
            "tenantId",
            "subjectType",
            "subjectId",
            "scopeKey",
            "maxActiveRuns",
            "maxActiveStages",
            "weight");

    private static final Pattern KEY = Pattern.compile("([a-z][A-Za-z0-9_]*)=");

    private AuditDetails() {}

    /**
     * Builds {@code key=value} pairs separated by one space, in the order given.
     *
     * @throws IllegalArgumentException when the pairs are malformed or a key is not on the whitelist
     */
    public static String of(Object... pairs) {
        if (pairs == null || pairs.length == 0 || pairs.length % 2 != 0) {
            throw new IllegalArgumentException("an audit detail is a list of key/value pairs");
        }
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < pairs.length; index += 2) {
            requireKey(String.valueOf(pairs[index]));
            if (index > 0) {
                out.append(' ');
            }
            out.append(pairs[index]).append('=').append(pairs[index + 1]);
        }
        return truncate(out.toString());
    }

    /**
     * Admits a detail that was already composed, requiring its <em>first</em> key to be a whitelisted
     * {@code key=value} at offset zero. Values are free-form and are never scanned for further keys: a
     * path such as {@code /srv/app=1.conf} or an argv such as {@code echo --color=auto} contains an
     * {@code =} that belongs to the value, not to the chain's vocabulary. Scanning the whole string
     * for {@code key=} shapes used to reject those legitimate details <em>after</em> the operation had
     * already run, leaving an unaudited success (and a push ledger row stuck IN_FLIGHT).
     *
     * <p>The returned value is the same string, truncated to the column's ceiling.
     */
    public static String checked(String detail) {
        if (detail == null || detail.isBlank()) {
            throw new IllegalArgumentException("an audit detail cannot be blank");
        }
        Matcher matcher = KEY.matcher(detail);
        if (!matcher.find() || matcher.start() != 0) {
            throw new IllegalArgumentException(
                    "an audit detail must begin with a whitelisted key=value, not free text: " + detail);
        }
        String firstKey = matcher.group(1);
        requireKey(firstKey);
        if ("reason".equals(firstKey)) {
            // Operator text is a reason= value beside a structural key, never the whole detail.
            throw new IllegalArgumentException(
                    "a reason is operator text, not the whole audit detail; name the structural key first: " + detail);
        }
        return truncate(detail);
    }

    /** The keys an operator may filter the chain by; exposed so a guard can compare it with the docs. */
    public static Set<String> keys() {
        return KEYS;
    }

    private static void requireKey(String key) {
        if (key == null || !KEYS.contains(key)) {
            throw new IllegalArgumentException("audit detail key '" + key + "' is not on the whitelist " + KEYS);
        }
    }

    private static String truncate(String detail) {
        return detail.length() <= AuditEvent.MAX_DETAIL_CHARS
                ? detail
                : detail.substring(0, AuditEvent.MAX_DETAIL_CHARS);
    }
}
