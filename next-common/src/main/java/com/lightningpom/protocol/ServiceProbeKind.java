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
 * What a constant service's liveness probe asks. {@link #NONE} is the default: the process is alive
 * and that is all the platform claims. TCP and HTTP are the two shapes that answer "the service accepts work"
 * without the platform learning a second scripting language.
 */
public enum ServiceProbeKind {
    NONE,
    TCP,
    HTTP
}
