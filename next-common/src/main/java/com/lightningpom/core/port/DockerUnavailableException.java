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
 * No Docker engine answered on this machine.
 *
 * <p>The message is deliberately generic, and callers log it without the cause. {@code DOCKER_HOST} may
 * carry a registry-style credential in its user-info part, and an agent log is a file operators share;
 * the exception's cause is kept for tests and for a debugger, not for the log line.
 */
public class DockerUnavailableException extends RuntimeException {

    public DockerUnavailableException(String reason, Throwable cause) {
        super(reason, cause);
    }
}
