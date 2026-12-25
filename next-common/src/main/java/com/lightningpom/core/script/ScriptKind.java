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
package com.lightningpom.core.script;

/**
 * What a stored script's body means.
 *
 * <p>{@link #SHELL} is a POSIX shell program: the body is handed to {@code sh -c} after expansion, and every
 * substituted value is single-quoted so it stays one word.
 *
 * <p>{@link #ARGV} is a command vector: the body carries one argument per line, and the control plane decodes
 * it into argv and dispatches it without a shell. Spaces, quotes and semicolons inside an argument are then
 * data, not syntax. The vector shape is the reason this kind exists: a command template that never needs a
 * shell should not be given one.
 */
public enum ScriptKind {
    SHELL,
    ARGV
}
