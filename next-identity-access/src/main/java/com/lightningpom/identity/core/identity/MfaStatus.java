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

/**
 * One account's MFA state as the console and the guard read it.
 *
 * <p>{@code pending} is not {@code enrolled}: a secret has been generated but no code has been proved yet. Login
 * treats it as unregistered so a half-finished enrollment can never satisfy the requirement.
 */
public record MfaStatus(boolean enrolled, boolean pending, boolean required) {

    public static final MfaStatus NONE = new MfaStatus(false, false, false);
}
