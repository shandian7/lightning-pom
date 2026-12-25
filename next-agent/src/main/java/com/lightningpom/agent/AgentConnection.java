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
package com.lightningpom.agent;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

/** Connection identity and enrollment settings of one agent process. */
public record AgentConnection(
        URI controlPlane,
        String agentName,
        Path dataDirectory,
        Duration attemptTimeout,
        boolean unsecuredOverride,
        String enrollmentCode) {}
