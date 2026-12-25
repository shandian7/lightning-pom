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
 * What an agent reports about one upgrade attempt, frame 84.
 *
 * <p>{@code STAGED} means the package landed and verified against the local anchor but the running agent is
 * untouched — the two-phase shape lets a bad signature or a cancel stop here. {@code ROLLED_BACK} and
 * {@code LOCAL_FAILED} are read from the helper's result file after the agent restarts, so the control plane
 * learns the helper's own outcome rather than guessing it from a version that did not move.
 */
public enum AgentUpgradePhase {
    STAGED,
    ROLLED_BACK,
    LOCAL_FAILED
}
