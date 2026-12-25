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

import java.util.Objects;

/** One stable menu entry. Titles are dictionary keys; a button names the action it exposes. */
public record MenuItem(
        String code, MenuKind kind, String parentCode, String route, String titleKey, Action action, int orderNo) {

    public MenuItem {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(titleKey, "titleKey");
        if (kind == MenuKind.PAGE && (route == null || route.isBlank())) {
            throw new IllegalArgumentException("a page menu entry needs a route");
        }
        if (kind == MenuKind.BUTTON && action == null) {
            throw new IllegalArgumentException("a button menu entry needs an action");
        }
    }
}
