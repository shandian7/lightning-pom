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
 * The machine refused to run the command, and said why.
 *
 * <p>It is a refusal and not a failure: the machine answered, and the answer is that its own policy would not
 * run this. A {@link CommandTimedOutException} says the machine went quiet; a
 * {@link CommandResultLostException} says the machine answered for a command that had already been accounted
 * for. Neither is this, and an operator reading one of them would look for a transport problem that is not
 * there.
 */
public class CommandRefusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String code;
    private final String field;

    public CommandRefusedException(String commandId, String code, String field, String reason) {
        super("command " + commandId + " was refused by the agent (" + code + "): " + reason);
        this.code = code;
        this.field = field == null ? "" : field;
    }

    /** The machine-readable reason, for the run row and the operator's console. */
    public String code() {
        return code;
    }

    /** Which part of the request was refused, so the operator knows what to change. */
    public String field() {
        return field;
    }
}
