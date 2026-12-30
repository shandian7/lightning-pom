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
package com.lightningpom.agent.session;

import com.github.dockerjava.api.exception.BadRequestException;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.UnauthorizedException;
import com.lightningpom.protocol.DockerFailure;
import java.util.Locale;

/**
 * Turns one engine failure into the small vocabulary the control plane stores in {@code reason=}. The previous
 * sentence was the same for a bad credential, a missing image and a dead socket, so an operator could not tell
 * which next step to take.
 *
 * <p>The cause chain is walked because the daemon wraps everything in its own exception to keep one answer for
 * "no engine"; the class it wrapped is the fact worth keeping. The class name only reaches the log: a docker-java
 * message can carry the engine's own text, and the host it names may be DOCKER_HOST with credentials in the
 * user-info part.
 */
final class DockerFailureClassifier {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private DockerFailureClassifier() {}

    static DockerFailure failure(String requestId, RuntimeException failure) {
        String reason = traverse(failure);
        if ("ENGINE_UNAVAILABLE".equals(reason) && failure.getMessage() != null) {
            reason = messageReason(failure.getMessage());
        }
        LOG.log(
                System.Logger.Level.WARNING,
                "docker request " + requestId + " failed: " + failure.getClass().getSimpleName() + " (" + reason + ")");
        return new DockerFailure(requestId, reason);
    }

    /** The first wrapped exception the vocabulary names, or {@code ENGINE_UNAVAILABLE} when none does. */
    private static String traverse(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            String reason = reasonOf(cause);
            if (reason != null) {
                return reason;
            }
        }
        return "ENGINE_UNAVAILABLE";
    }

    private static String reasonOf(Throwable cause) {
        if (cause instanceof StdinBudgetExhaustedException) {
            return "STDIN_BUDGET";
        }
        if (cause instanceof UnauthorizedException) {
            return "UNAUTHORIZED";
        }
        if (cause instanceof NotFoundException) {
            return "NOT_FOUND";
        }
        if (cause instanceof ConflictException) {
            return "CONFLICT";
        }
        if (cause instanceof BadRequestException) {
            return "REJECTED";
        }
        return null;
    }

    private static String messageReason(String message) {
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("manifest unknown")) {
            return "MANIFEST_UNKNOWN";
        }
        return lower.contains("no such") ? "NOT_FOUND" : "ENGINE_UNAVAILABLE";
    }
}
