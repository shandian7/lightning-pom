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
 * No runner can take this build. Four shapes, one HTTP answer (409): the platform will not guess a machine.
 *
 * <p>{@code NO_RUNNER} - the tenant has no connected runner advertising {@code build}; {@code AMBIGUOUS} -
 * several are connected and the request named none; {@code UNKNOWN} - the named id is not a runner of this
 * tenant; {@code OFFLINE} - it is, but it holds no live session right now.
 */
public class BuildRunnerUnavailableException extends RuntimeException {

    public enum Reason {
        NO_RUNNER,
        AMBIGUOUS,
        UNKNOWN,
        OFFLINE
    }

    private final Reason reason;

    public BuildRunnerUnavailableException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
