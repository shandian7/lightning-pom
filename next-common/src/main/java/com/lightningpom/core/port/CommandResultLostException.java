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
package com.lightningpom.core.port;

/**
 * The agent reported it is no longer running this command, and no result frame for it ever arrived.
 *
 * <p>Kept distinct from {@link CommandTimedOutException} because the two say different things about the
 * machine: a timeout means nobody answered and the process may still be alive, while this one means the
 * machine answered about its own work and this command is not in it. What is lost is the outcome — exit
 * status and output counts are unrecoverable, so nothing here invents them.
 */
public class CommandResultLostException extends RuntimeException {

    public CommandResultLostException(String message) {
        super(message);
    }
}
