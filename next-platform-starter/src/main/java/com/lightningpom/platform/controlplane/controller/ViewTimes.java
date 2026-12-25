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
package com.lightningpom.platform.controlplane.controller;

import java.time.Instant;

/**
 * The one place a view turns an instant into the contract's epoch-millis number. Every time field on the wire
 * is epoch millis (the 2026-11-20 audit-remediation batch unified the three representations the console used to
 * carry); a nullable instant becomes a nullable number through here, so no view repeats the null guard.
 */
public final class ViewTimes {

    private ViewTimes() {}

    public static Long epochMilli(Instant instant) {
        return instant == null ? null : instant.toEpochMilli();
    }
}
