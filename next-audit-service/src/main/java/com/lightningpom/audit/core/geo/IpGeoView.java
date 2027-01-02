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
package com.lightningpom.audit.core.geo;

import com.lightningpom.core.geo.IpScope;

/**
 * The derived geo answer for one recorded source address.
 *
 * <p>{@code location} is a display-ready place label built from the dataset, and is null whenever the scope
 * is not {@code PUBLIC} or no range matched. It is deliberately not localised here: "内网"/"本地"/"未知" are
 * the console's words for {@code PRIVATE}/{@code LOCAL}/null, and the server only reports the class.
 */
public record IpGeoView(IpScope scope, String location) {

    public IpGeoView {
        scope = scope == null ? IpScope.NONE : scope;
        location = location == null || location.isBlank() ? null : location;
    }

    public static IpGeoView none() {
        return new IpGeoView(IpScope.NONE, null);
    }
}
