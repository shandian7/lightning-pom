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
 * A stored script that cannot be turned into one command: a malformed placeholder, a placeholder nobody
 * supplied a value for, an ambiguous name, or a value that cannot be an argument.
 *
 * <p>Extends {@link IllegalArgumentException} on purpose: the HTTP boundary already answers that family with
 * 400 and the message, which is what a caller needs — the sentence names the placeholder they forgot.
 */
public class ScriptTemplateException extends IllegalArgumentException {

    public ScriptTemplateException(String message) {
        super(message);
    }
}
