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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.protocol.SwarmServiceSpec;
import java.util.List;

record NodeView(String id, String name, String address, String state, String role, String availability) {}

record ServiceView(
        String id, String name, String image, String mode, int replicas, SwarmServiceSpec spec, Long version) {}

record TaskView(String id, String name, String serviceId, String nodeId, String desiredState, String state) {}

record RemoveRequest(String confirmName) {}

record ImageRequest(String image, long version) {}

record UpsertRequest(long version, SwarmServiceSpec spec) {}

record ServiceUpsertedView(String id, boolean created) {}

record InitRequest(Boolean confirmInit, String listenAddr, String advertiseAddr, Boolean force) {}

record JoinRequest(
        Boolean confirmJoin, List<String> remoteAddrs, String joinToken, String listenAddr, String advertiseAddr) {}

record LeaveRequest(String confirmSwarmId, Boolean force) {}

record NodeRemoveRequest(String confirmNodeId) {}

record NodeUpdateRequest(String availability, String role) {}
