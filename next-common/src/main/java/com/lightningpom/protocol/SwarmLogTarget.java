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
 * What a Swarm log stream follows: one service (the manager fans it out to its tasks) or one task.
 *
 * <p>The engine exposes the two as separate endpoints because they answer different questions: a service log is
 * what the service as a whole printed, and a task's log is what one replica on one node printed. The operator
 * picks the target; the platform never guesses one from the other.
 */
public enum SwarmLogTarget {
    SERVICE,
    TASK
}
