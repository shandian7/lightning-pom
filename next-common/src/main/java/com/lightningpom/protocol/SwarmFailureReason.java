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
 * Why a Swarm question could not be answered.
 *
 * <p>Two codes, because the operator's next step differs: {@code SWARM_UNAVAILABLE} says this machine cannot
 * answer - it is not a Swarm manager, it has not joined a swarm, or its engine is not there - so the next step
 * is to pick the manager; {@code SWARM_REJECTED} says the engine understood the question and refused it.
 *
 * <p>The names are the wire spelling, so both ends read the same string: the agent sends it in the failure
 * frame's reason and the control plane turns it into the status an operator reads.
 */
public enum SwarmFailureReason {
    SWARM_UNAVAILABLE,
    SWARM_REJECTED
}
