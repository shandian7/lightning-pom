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
 * What the second-factor half of a sign-in answered.
 *
 * <p>Outside the use-case package because ArchUnit requires every operation there to name the caller first; an
 * enum's generated {@code values()} cannot, and moving the enum is the fix that keeps the rule intact.
 */
public enum MfaLoginOutcome {
    NOT_REQUIRED,
    OK,
    REQUIRED,
    INVALID,
    REPLAYED
}
