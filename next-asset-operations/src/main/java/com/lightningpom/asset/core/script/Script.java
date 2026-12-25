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
package com.lightningpom.asset.core.script;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.script.ScriptKind;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One script an operator has recorded for a tenant: a name, a body, and the arguments it defaults to.
 *
 * <p>The tenant is a component of the identity, not an attribute a query may forget — every store method
 * takes it, the same shape the audit chain and the asset registry use.
 *
 * <p>Deliberately not here: the machines a script runs on. The old platform bound {@code nodeIds} to the
 * script row, so changing the target meant editing the script itself. Here the target is an argument of the
 * run, which keeps one script reusable across a fleet and keeps the body's history about the body.
 *
 * <p>The body is stored as written. Variable expansion and secret injection happen at run time on the
 * control plane, so what is stored is what an operator reviewed, not a half-rendered template.
 *
 * <p>{@link ScriptKind} says how the body is read: a shell program, or an argv vector encoded one argument
 * per line. The two kinds share the row, the routes, the history and the expansion layer; only the last step
 * of a run differs, and that is where the ARGV kind avoids a shell entirely.
 */
public record Script(
        UUID id,
        TenantId tenant,
        String name,
        String description,
        String body,
        String defaultArgs,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy,
        ScriptKind kind) {

    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_DESCRIPTION_CHARS = 512;
    /**
     * The body's ceiling, held at the storage boundary for the reason the other widths are: MySQL runs
     * STRICT_TRANS_TABLES and refuses an over-long value where SQLite accepts it, so the refusal has to
     * happen before the write and name the limit.
     */
    public static final int MAX_BODY_CHARS = 65_536;

    public static final int MAX_DEFAULT_ARGS_CHARS = 512;

    /** The pre-ARGV shape: an existing caller with no kind is a shell script. */
    public Script(
            UUID id,
            TenantId tenant,
            String name,
            String description,
            String body,
            String defaultArgs,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy) {
        this(
                id,
                tenant,
                name,
                description,
                body,
                defaultArgs,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                ScriptKind.SHELL);
    }

    public Script {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        kind = kind == null ? ScriptKind.SHELL : kind;
        name = requireText(name, "name", MAX_NAME_CHARS);
        body = requireText(body, "body", MAX_BODY_CHARS);
        ScriptCommand.validate(kind, body);
        description = optionalText(description, "description", MAX_DESCRIPTION_CHARS);
        defaultArgs = optionalText(defaultArgs, "defaultArgs", MAX_DEFAULT_ARGS_CHARS);
    }

    /** A new version of the same script: the identity and the creation facts stay, the content moves. */
    public Script withContent(
            String name, String description, String body, String defaultArgs, ScriptKind kind, Instant at, String by) {
        return new Script(id, tenant, name, description, body, defaultArgs, createdAt, createdBy, at, by, kind);
    }

    private static String requireText(String value, String what, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(what + " is longer than " + max + " characters");
        }
        return value;
    }

    private static String optionalText(String value, String what, int max) {
        if (value == null) {
            return "";
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(what + " is longer than " + max + " characters");
        }
        return value;
    }
}
