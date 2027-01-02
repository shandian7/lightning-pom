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
package com.lightningpom.observability.core.monitor;

/** The five monitoring kinds a monitor item can be. Each kind owns its target format and its probe. */
public enum MonitorKind {
    /** An HTTP(S) URL: reachability, status class and response time. */
    HTTP,
    /** A TLS endpoint whose certificate expiry (and trust chain) is watched. */
    SSL,
    /** A TCP endpoint: whether a connection can be opened at all. */
    PORT,
    /** An agent's resource sample compared with a percentage threshold. */
    NODE_THRESHOLD,
    /** A supervised service's runtime state. */
    SERVICE_STATUS
}
