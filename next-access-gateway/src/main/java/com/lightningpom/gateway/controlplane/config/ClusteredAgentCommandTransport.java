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
package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.gateway.controlplane.session.ClusteredCommandGateway;

/**
 * The command gateway a clustered deployment drives its agents through.
 *
 * <p>It wraps the local transport, so a command either runs on this instance or is claimed by another one.
 */
public record ClusteredAgentCommandTransport(ClusteredCommandGateway gateway) {}
