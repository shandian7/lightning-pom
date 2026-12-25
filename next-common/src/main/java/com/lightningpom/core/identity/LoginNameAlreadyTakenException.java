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
package com.lightningpom.core.identity;

public class LoginNameAlreadyTakenException extends RuntimeException {

    public LoginNameAlreadyTakenException(String loginName) {
        super("a user already answers to " + loginName);
    }

    /**
     * The same conflict with the sentence the caller needs next. Used by the invitation routes, where a taken
     * name does not mean "pick another" but "this person already has an account, grant it a role instead".
     */
    public LoginNameAlreadyTakenException(String loginName, String guidance) {
        super("a user already answers to " + loginName + "; " + guidance);
    }
}
