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

import java.util.Set;

/**
 * The only roles the first version has. Keeping them an enum rather than rows in a permission table
 * is deliberate: an operator can be granted more later, but nothing can reference a role that does
 * not exist here.
 */
public enum Role {

    /** Can mint enrollment codes, revoke agents and read every audit record in the tenant. */
    OWNER,

    /** Can run commands on enrolled agents and read audit records. */
    OPERATOR,

    /** Reads agents and audit records, changes nothing. */
    OBSERVER;

    /**
     * The one way a role name from a request body becomes an enum constant.
     *
     * <p>{@code valueOf} answers a malformed name with the JDK's own sentence, which names this class and the
     * constant that failed - an internal detail returned to any authenticated caller, OBSERVER included. One
     * authored refusal instead: the caller learns the three names it may use and nothing about the class layout.
     */
    public static Role parse(String name) {
        if (name != null) {
            for (Role role : values()) {
                if (role.name().equals(name)) {
                    return role;
                }
            }
        }
        throw new IllegalArgumentException("role must be one of OWNER, OPERATOR, OBSERVER");
    }

    public static Set<Role> ownerOnly() {
        return Set.of(OWNER);
    }

    public static Set<Role> operatorsAndAbove() {
        return Set.of(OWNER, OPERATOR);
    }

    public static Set<Role> everyone() {
        return Set.of(OWNER, OPERATOR, OBSERVER);
    }
}
