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
 * The trigger is valid but its minimum interval has not elapsed.
 *
 * <p>This is a different answer from {@link ScriptTriggerRejectedException}: the caller holds a live
 * credential and may try again, so 429 with the interval is actionable where 401 would send them looking for a
 * new token. It is still rate limiting rather than a statement about the caller's rights.
 */
public class ScriptTriggerThrottledException extends RuntimeException {

    private final int minIntervalSeconds;

    public ScriptTriggerThrottledException(int minIntervalSeconds) {
        super("this trigger may run at most once every " + minIntervalSeconds + " seconds");
        this.minIntervalSeconds = minIntervalSeconds;
    }

    public int minIntervalSeconds() {
        return minIntervalSeconds;
    }
}
