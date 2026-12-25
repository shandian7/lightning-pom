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

/** Core command result fields: command id, exit status, digests and truncation flags. */
public record CommandResultCore(
        String commandId,
        Integer exitCode,
        OpaqueBytes stdoutSha256,
        int stdoutBytes,
        OpaqueBytes stderrSha256,
        int stderrBytes,
        boolean truncated,
        boolean timedOut,
        boolean outputIncomplete) {}
