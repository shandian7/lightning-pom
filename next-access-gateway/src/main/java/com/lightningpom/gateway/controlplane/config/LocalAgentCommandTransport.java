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

import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;

/**
 * The command gateway a standalone deployment drives its agents through.
 *
 * <p>It is a bean of its own so that the clustered transport can wrap it: the cluster's transport needs the
 * local one underneath, and a plain type is what lets both live in one bean graph.
 */
public record LocalAgentCommandTransport(WebSocketCommandGateway gateway) {}
