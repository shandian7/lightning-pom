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

/** A submitted TOTP code did not prove possession. {@code replayed} separates "wrong" from "already spent". */
public class MfaCodeRejectedException extends RuntimeException {

    private final boolean replayed;

    public MfaCodeRejectedException(boolean replayed) {
        super(replayed ? "this code has already been used" : "the code is not correct");
        this.replayed = replayed;
    }

    public boolean replayed() {
        return replayed;
    }
}
