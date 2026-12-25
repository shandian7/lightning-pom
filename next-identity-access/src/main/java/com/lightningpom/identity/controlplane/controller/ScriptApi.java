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
package com.lightningpom.identity.controlplane.controller;

import com.lightningpom.core.script.ScriptKind;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptTrigger;
import com.lightningpom.identity.client.ScriptRecord;
import com.lightningpom.identity.core.identity.UserDirectory;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** The request and answer shapes of the script routes. */
record ScriptRequest(String name, String description, String body, ScriptKind kind, String defaultArgs) {}

record ScriptUpdateRequest(
        String name,
        String description,
        String body,
        ScriptKind kind,
        String defaultArgs,
        long expectedUpdatedAtEpochMillis) {}

record ScriptView(
        String id,
        String name,
        String description,
        String body,
        ScriptKind kind,
        String defaultArgs,
        long createdAtEpochMillis,
        String createdBy,
        String createdByName,
        long updatedAtEpochMillis,
        String updatedBy,
        String updatedByName) {

    static ScriptView of(ScriptRecord script, Map<String, String> names) {
        return new ScriptView(
                script.id().toString(),
                script.name(),
                script.description(),
                script.body(),
                script.kind(),
                script.defaultArgs(),
                script.createdAt().toEpochMilli(),
                script.createdBy(),
                names.get(script.createdBy()),
                script.updatedAt().toEpochMilli(),
                script.updatedBy(),
                names.get(script.updatedBy()));
    }
}

record ScriptRunRequest(
        String agentId, Map<String, String> variables, Map<String, String> secretRefs, Long timeoutMillis) {}

record ScriptRunView(
        String id,
        String agentId,
        String commandId,
        String actor,
        long startedAtEpochMillis,
        Integer exitCode,
        String status) {

    static ScriptRunView of(ScriptRun run) {
        return new ScriptRunView(
                run.id().toString(),
                run.agentId().value().toString(),
                run.commandId(),
                run.actor(),
                run.startedAt().toEpochMilli(),
                run.exitCode(),
                run.status().name());
    }
}

record DeleteView(String id, boolean deleted) {}

record ScriptTriggerRequest(
        String name,
        String agentId,
        Map<String, String> variables,
        Integer minIntervalSeconds,
        Long expiresAtEpochMillis) {}

record ScriptTriggerView(
        String id,
        String name,
        String tokenPrefix,
        String agentId,
        int variables,
        int minIntervalSeconds,
        Long expiresAtEpochMillis,
        Long revokedAtEpochMillis,
        Long lastUsedAtEpochMillis,
        long createdAtEpochMillis,
        String createdBy,
        String state) {

    static ScriptTriggerView of(ScriptTrigger trigger, Instant now) {
        return new ScriptTriggerView(
                trigger.id().toString(),
                trigger.name(),
                trigger.tokenPrefix(),
                trigger.agentId().value().toString(),
                trigger.variables().size(),
                trigger.minIntervalSeconds(),
                ScriptApiSupport.epochMilli(trigger.expiresAt()),
                ScriptApiSupport.epochMilli(trigger.revokedAt()),
                ScriptApiSupport.epochMilli(trigger.lastUsedAt()),
                trigger.createdAt().toEpochMilli(),
                trigger.createdBy(),
                trigger.stateAt(now));
    }
}

record ScriptTriggerCreatedView(ScriptTriggerView trigger, String token) {}

record ScriptTriggerRevokedView(String id, boolean revoked) {}

/** Shared request checks and actor-name lookup for the script routes. */
final class ScriptApiSupport {

    private ScriptApiSupport() {}

    static void requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
    }

    static void requireAgentId(String agentId) {
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("agentId is required");
        }
    }

    static Map<String, String> namesOf(UserDirectory users, ScriptRecord script) {
        return users.namesOf(List.of(script.createdBy(), script.updatedBy()));
    }

    /** The one place a view turns an instant into the contract's epoch-millis number. */
    static Long epochMilli(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }
}
