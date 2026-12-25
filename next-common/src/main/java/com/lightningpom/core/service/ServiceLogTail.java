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
package com.lightningpom.core.service;

/**
 * One bounded answer about a service's output. The text is the newest lines the agent could read within
 * its byte budget; {@code truncated} says older lines exist beyond the answer, so the control plane never presents
 * a tail as the whole history.
 */
public record ServiceLogTail(String text, boolean truncated, int lines) {

    public ServiceLogTail {
        if (text == null) {
            throw new IllegalArgumentException("a log tail carries its text");
        }
        if (lines < 0) {
            throw new IllegalArgumentException("lines cannot be negative");
        }
    }
}
