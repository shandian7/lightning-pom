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
package com.lightningpom.system.controlplane.api.groups;

/** Grouped fields for the upgrade job view. */
public final class UpgradeJobViewGroups {

    private UpgradeJobViewGroups() {}

    public record JobViewIdentity(String id, String target, String tenantId, String agentId) {}

    public record JobViewProgress(String fromVersion, String toVersion, String stage, int percent, String detail) {}

    public record JobViewBundle(String packageName, String packageSha256) {}

    public record JobViewAudit(String createdBy, String createdAt, String updatedAt, boolean inFlight) {}
}
