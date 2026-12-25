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
package com.lightningpom.core.usecase;

import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.protocol.CommandResult;

/**
 * What one script run produced: the history row it wrote and the command result the machine reported.
 *
 * <p>Both are returned because they answer different questions - the row is what the next reader of the
 * history sees, the result is what the caller who waited on the command sees - and neither can be rebuilt
 * from the other (the row does not store the output digests).
 */
public record ScriptRunOutcome(ScriptRun run, CommandResult result) {}
