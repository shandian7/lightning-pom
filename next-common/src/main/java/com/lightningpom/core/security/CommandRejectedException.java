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
package com.lightningpom.core.security;

/**
 * A command was refused by the deployment's defence-in-depth deny policy before it reached the machine
 * (P2#15). Distinct from an authorization failure: RBAC already passed - this is the optional speed bump
 * against a dangerous literal argv, and the refusal is recorded as a `command.rejected` audit event.
 */
public class CommandRejectedException extends RuntimeException {

    private final String reason;

    public CommandRejectedException(String reason) {
        super("the command was refused by the deployment policy: " + reason);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
