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
 * Anything that belongs to one file transfer rather than one command.
 *
 * <p>The session needs this to route a decoded frame without knowing every frame type by name: the reply
 * queue is keyed by transfer, and asking each frame for its own id is less coupling than a switch over the
 * message table that has to be edited every time a frame is added.
 */
public interface TransferFrame {

    String transferId();
}
