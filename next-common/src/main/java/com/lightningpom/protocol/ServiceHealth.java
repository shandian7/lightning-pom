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
package com.lightningpom.protocol;

/**
 * The last probe verdict for one constant service. {@link #UNKNOWN} means nobody asked yet, the service
 * is not running, or the probe is {@code NONE}; it is not the same answer as "healthy" and must not be rendered
 * as a green light.
 */
public enum ServiceHealth {
    UNKNOWN,
    HEALTHY,
    UNHEALTHY
}
