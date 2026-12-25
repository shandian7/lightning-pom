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
package com.lightningpom.asset.core.script;

/**
 * A {@code secretRefs} entry points at an asset whose credential is a private key, not a password.
 *
 * <p>A script secret is injected as one quoted word into a shell command; a private key is a multi-line
 * document whose only legitimate consumer here is an SSH handshake. Refusing by the asset's name tells the
 * operator which reference to change instead of silently injecting a key into a command that cannot use it.
 */
public class ScriptSecretNotInjectableException extends IllegalArgumentException {

    public ScriptSecretNotInjectableException(String message) {
        super(message);
    }
}
