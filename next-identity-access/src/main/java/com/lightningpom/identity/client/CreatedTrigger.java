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
package com.lightningpom.identity.client;

import com.lightningpom.core.script.ScriptTrigger;

/**
 * A freshly minted public door into a script: the row, and the plaintext token.
 *
 * <p>The token exists in this answer and nowhere else. The row keeps only its SHA-256 and an eight-character
 * prefix, so a later read can name the trigger without being able to use it.
 */
public record CreatedTrigger(ScriptTrigger trigger, String token) {}
