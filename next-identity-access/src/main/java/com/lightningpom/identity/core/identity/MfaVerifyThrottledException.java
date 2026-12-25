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
 * Too many wrong second-factor codes from one source. Kept apart from an invalid code so the client can stop
 * prompting rather than telling the person their current code is wrong.
 */
public final class MfaVerifyThrottledException extends RuntimeException {

    public MfaVerifyThrottledException() {
        super("too many second-factor attempts from this source; wait before trying again");
    }
}
