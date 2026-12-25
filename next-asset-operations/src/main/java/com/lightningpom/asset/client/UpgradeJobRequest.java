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
package com.lightningpom.asset.client;

import java.util.UUID;

/**
 * The body of one agent upgrade job request: the attempt, the versions it moves between and the package it
 * moves.
 *
 * <p>The fields are the ones the job ledger already holds, so the owning service writes its own row rather
 * than translating the caller's words into its own vocabulary.
 */
public record UpgradeJobRequest(
        String tenantId,
        String agentId,
        UUID jobId,
        String fromVersion,
        String toVersion,
        String packageName,
        String packageSha256) {}
