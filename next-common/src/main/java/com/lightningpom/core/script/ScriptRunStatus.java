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
 * How a script run ended, as the one field an operator filters the history by.
 *
 * <p>The command's own result already carries an exit code and a timeout flag, so this is not a second
 * source of truth: it is the classification of those two facts into the four answers a person actually
 * asks for. {@code ABORTED} and {@code TIMED_OUT} both have a null exit code - the process did not exit,
 * it was stopped or killed - and are kept apart because "somebody stopped it" and "it ran too long" send
 * an operator to different places.
 */
public enum ScriptRunStatus {

    /** The process exited with code 0. */
    COMPLETED,

    /** The process exited with a non-zero code. */
    FAILED,

    /** A command nobody's process reported an exit for: it was stopped. */
    ABORTED,

    /** The command was still running at its deadline and was killed. */
    TIMED_OUT
}
