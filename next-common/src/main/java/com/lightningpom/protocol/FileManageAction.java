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
 * The read-only half of agent file management. {@link #ROOTS} names the roots the agent exposes,
 * {@link #LIST} lists one directory, and {@link #READ_TEXT} reads a bounded text preview. Writes are a
 * separate slice: one frame family that could write would make the read-only promise impossible to
 * state.
 */
public enum FileManageAction {
    ROOTS,
    LIST,
    READ_TEXT
}
