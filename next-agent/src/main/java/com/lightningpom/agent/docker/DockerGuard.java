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
package com.lightningpom.agent.docker;

import com.lightningpom.core.port.DockerUnavailableException;
import java.util.function.Supplier;

/**
 * The two translations every local engine call shares: a listing failure and an action failure become the one
 * answer the caller knows how to use, with the host never in the sentence.
 *
 * <p>The resource is named only in the sentence; the host never appears (see {@code LocalDockerDaemon#version()}).
 */
final class DockerGuard {

    private DockerGuard() {}

    static <T> T reading(String resource, Supplier<T> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            throw new DockerUnavailableException("the local docker engine did not answer while listing " + resource, e);
        }
    }

    static void acting(String what, Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            throw new DockerUnavailableException("the local docker engine did not answer while " + what, e);
        }
    }
}
