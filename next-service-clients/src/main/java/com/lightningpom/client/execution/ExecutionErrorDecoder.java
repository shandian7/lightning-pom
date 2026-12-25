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
package com.lightningpom.client.execution;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.service.ServiceRejectedException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.ErrorCode;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns one refusal from the access gateway's internal execution doors back into the domain exception
 * the calling use case branches on.
 *
 * <p>The gateway states the reason as a small {@code {code, message}} body beside an HTTP status; each
 * execution port has its own vocabulary for the conflict code, so the translation is chosen per port
 * rather than guessed from one shared set.
 */
public final class ExecutionErrorDecoder {

    private static final String SERVICE = "access-gateway";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ExecutionErrorDecoder() {}

    /** A Docker or Swarm call refused. */
    public static RuntimeException docker(String operation, RestClientException failure) {
        Response response = response(operation, failure);
        return response == null ? unreachable(operation, failure) : docker(operation, response);
    }

    /** The same refusal decoded from a status and body read off a streaming door. */
    public static RuntimeException dockerStatus(String operation, int status, String body) {
        return docker(operation, response(operation, status, body));
    }

    private static RuntimeException docker(String operation, Response response) {
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException(response.message());
            case 404 -> new AgentNotFoundException(response.message());
            case 503 -> new AgentUnreachableException(response.message());
            case 422 -> AgentPolicyUnsupportedException.carryingMessage(response.message());
            case 409 -> new DockerRejectedException(reason(response.code()), response.message());
            default -> refused(operation, response.status());
        };
    }

    /** A command refused or refused to abort. */
    public static RuntimeException commandAbort(String operation, RestClientException failure) {
        Response response = response(operation, failure);
        if (response == null) {
            return unreachable(operation, failure);
        }
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException(response.message());
            case 404 -> new AgentNotFoundException(response.message());
            case 503 -> new AgentUnreachableException(response.message());
            case 422 -> AgentPolicyUnsupportedException.carryingMessage(response.message());
            case 409 -> new CommandAbortRefusedException(errorCode(response.code()), response.message());
            default -> refused(operation, response.status());
        };
    }

    /** A command dispatch that timed out, lost its result, was refused, or never reached the agent. */
    public static RuntimeException commandDispatch(
            String operation, CommandExecutionSpec spec, RestClientException failure) {
        Response response = response(operation, failure);
        if (response == null) {
            return unreachable(operation, failure);
        }
        if ("COMMAND_RESULT_LOST".equals(response.code())) {
            return new CommandResultLostException(response.message());
        }
        if (response.status() == 504 || "COMMAND_TIMED_OUT".equals(response.code())) {
            return new CommandTimedOutException(response.message());
        }
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException(response.message());
            case 404 -> new AgentNotFoundException(response.message());
            case 503 -> new AgentUnreachableException(response.message());
            case 422 -> AgentPolicyUnsupportedException.carryingMessage(response.message());
            case 409 ->
                new CommandRefusedException(spec.commandId(), response.code(), response.field(), response.message());
            default -> refused(operation, response.status());
        };
    }

    /** A service definition or action refused. */
    public static RuntimeException service(String operation, RestClientException failure) {
        Response response = response(operation, failure);
        if (response == null) {
            return unreachable(operation, failure);
        }
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException(response.message());
            case 404 -> new AgentNotFoundException(response.message());
            case 503 -> new AgentUnreachableException(response.message());
            case 422 -> AgentPolicyUnsupportedException.carryingMessage(response.message());
            case 409 -> new ServiceRejectedException(response.message());
            default -> refused(operation, response.status());
        };
    }

    /** A file operation refused, carrying the protocol error code. */
    public static RuntimeException file(String operation, RestClientException failure) {
        Response response = response(operation, failure);
        if (response == null) {
            return unreachable(operation, failure);
        }
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException(response.message());
            case 404 -> new AgentNotFoundException(response.message());
            case 503 -> new AgentUnreachableException(response.message());
            case 422 -> AgentPolicyUnsupportedException.carryingMessage(response.message());
            case 409 -> new FileTransferRejectedException(errorCode(response.code()), response.message());
            default -> refused(operation, response.status());
        };
    }

    /** An agent-upgrade conversation refused. */
    public static RuntimeException upgrade(String operation, RestClientException failure) {
        Response response = response(operation, failure);
        if (response == null) {
            return unreachable(operation, failure);
        }
        return switch (response.status()) {
            case 400 -> new IllegalArgumentException(response.message());
            case 404 -> new AgentNotFoundException(response.message());
            case 503 -> new AgentUnreachableException(response.message());
            case 422 -> AgentPolicyUnsupportedException.carryingMessage(response.message());
            case 409 ->
                new IllegalStateException(
                        "agent upgrade " + operation + " was refused: " + response.message(), failure);
            default -> refused(operation, response.status());
        };
    }

    private static IllegalStateException unreachable(String operation, Throwable failure) {
        return new IllegalStateException(SERVICE + " could not be reached for " + operation, failure);
    }

    private static IllegalStateException refused(String operation, int status) {
        return new IllegalStateException(SERVICE + " refused " + operation + " with " + status);
    }

    private static Response response(String operation, RestClientException failure) {
        if (!(failure instanceof RestClientResponseException refused)) {
            return null;
        }
        return response(operation, refused.getStatusCode().value(), refused.getResponseBodyAsString());
    }

    private static Response response(String operation, int status, String text) {
        ErrorBody body = null;
        try {
            if (text != null && !text.isBlank()) {
                body = JSON.readValue(text, ErrorBody.class);
            }
        } catch (RuntimeException malformed) {
            // swallow: a body this build cannot read is still a refusal; the status remains the answer.
        }
        if (body == null) {
            return new Response(status, null, operation + " was refused with " + status, null);
        }
        return new Response(status, body.code(), body.message(), body.field());
    }

    private static DockerRejectedException.Reason reason(String code) {
        try {
            return DockerRejectedException.Reason.valueOf(code);
        } catch (RuntimeException unknown) {
            // swallow: an unknown reason code falls back to FAILED; callers branch on the enum, not raw text.
            return DockerRejectedException.Reason.FAILED;
        }
    }

    private static ErrorCode errorCode(String code) {
        try {
            return ErrorCode.valueOf(code);
        } catch (RuntimeException unknown) {
            // swallow: an unknown protocol code falls back to INTERNAL; the refusal status still carries failure.
            return ErrorCode.INTERNAL;
        }
    }

    private record Response(int status, String code, String message, String field) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ErrorBody(String code, String message, String field) {}
}
