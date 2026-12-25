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

import java.util.List;
import java.util.UUID;

record PullRequest(String image, String registryHost) {}

record PullAccepted(UUID pullId) {}

record ExecRequest(List<String> command, String user) {

    public ExecRequest {
        if (command == null) {
            throw new IllegalArgumentException("command must name at least one argument");
        }
        for (int index = 0; index < command.size(); index++) {
            if (command.get(index) == null) {
                throw new IllegalArgumentException("command[" + index + "] must not be null");
            }
        }
        command = List.copyOf(command);
    }
}

record ExecAccepted(UUID execId) {}

record ExecInputRequest(String text) {}

record RemoveImageRequest(String image, boolean force) {}

record ContainerView(String id, String name, String image, String state, String status) {}

record ImageView(String id, List<String> repoTags, long sizeBytes, long createdEpochSeconds) {}

record NetworkView(String id, String name, String driver, String scope) {}

record VolumeView(String name, String driver, String mountpoint) {}
