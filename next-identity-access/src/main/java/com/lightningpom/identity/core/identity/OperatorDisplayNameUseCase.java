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
package com.lightningpom.identity.core.identity;

import com.lightningpom.core.identity.UserStore;
import java.util.Objects;
import java.util.UUID;

/**
 * The signed-in operator's human-readable name for the surfaces that say who is here (the rail's account
 * card, the account screen).
 *
 * <p>The {@code Principal} stays a stable UUID because it is the session index, the audit actor and the
 * tenancy key all at once - folding a display string into it would change serialized sessions and every
 * place that passes the id as text. So the readable name is read from the account on demand: the display
 * name when one is set, else the login name, else {@code null} and the caller falls back to the id.
 */
public final class OperatorDisplayNameUseCase {

    private final UserStore users;

    public OperatorDisplayNameUseCase(UserStore users) {
        this.users = Objects.requireNonNull(users);
    }

    public String of(UUID userId) {
        return users.findById(userId)
                .map(account -> {
                    if (account.displayName() != null && !account.displayName().isBlank()) {
                        return account.displayName();
                    }
                    return account.loginName();
                })
                .orElse(null);
    }
}
