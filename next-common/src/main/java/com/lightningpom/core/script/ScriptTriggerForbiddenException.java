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
package com.lightningpom.core.script;

/**
 * A valid trigger whose owner may no longer run scripts, or whose tenant is suspended.
 *
 * <p>It is a 403 like any other authorization refusal, but it is its own type so the answer can name the
 * trigger's owner in the third person instead of quoting a user id: the caller on this door is anonymous, and
 * the one fact it must not learn is which account the row belongs to.
 */
public class ScriptTriggerForbiddenException extends RuntimeException {

    public static final String OWNER_REVOKED = "the operator who created this trigger may no longer run scripts";

    public ScriptTriggerForbiddenException() {
        this(OWNER_REVOKED);
    }

    public ScriptTriggerForbiddenException(String message) {
        super(message);
    }
}
