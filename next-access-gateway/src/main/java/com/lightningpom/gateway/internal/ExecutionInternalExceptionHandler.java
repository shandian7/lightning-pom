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
package com.lightningpom.gateway.internal;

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
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The execution doors' error answers: one small body carrying the reason code the calling service
 * branches on, in place of a 500 that would erase whether the agent was unreachable, refused, or the
 * request was malformed.
 *
 * <p>Scoped to this package so the gateway's public API keeps its existing handlers.
 */
@RestControllerAdvice(basePackages = "com.lightningpom.gateway.internal")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ExecutionInternalExceptionHandler {

    /** A request that named no agent or an id that is not a UUID, or one the gateway refused as malformed. */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorView> badRequest(IllegalArgumentException refused) {
        return answer(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", refused.getMessage());
    }

    /** The tenant has no such agent. */
    @ExceptionHandler(AgentNotFoundException.class)
    ResponseEntity<ErrorView> notFound(AgentNotFoundException absent) {
        return answer(HttpStatus.NOT_FOUND, "AGENT_NOT_FOUND", absent.getMessage());
    }

    /** Nothing holds a live session for the agent. */
    @ExceptionHandler(AgentUnreachableException.class)
    ResponseEntity<ErrorView> unreachable(AgentUnreachableException unreachable) {
        return answer(HttpStatus.SERVICE_UNAVAILABLE, "AGENT_UNREACHABLE", unreachable.getMessage());
    }

    /** Docker or Swarm refused; the enum name is the protocol reason. */
    @ExceptionHandler(DockerRejectedException.class)
    ResponseEntity<ErrorView> dockerRejected(DockerRejectedException refused) {
        return answer(HttpStatus.CONFLICT, refused.reason().name(), refused.getMessage());
    }

    /** A file transfer the agent refused, carrying the protocol error code. */
    @ExceptionHandler(FileTransferRejectedException.class)
    ResponseEntity<ErrorView> fileRejected(FileTransferRejectedException refused) {
        return answer(HttpStatus.CONFLICT, refused.code().name(), refused.getMessage());
    }

    /** A service definition or action the agent refused. */
    @ExceptionHandler(ServiceRejectedException.class)
    ResponseEntity<ErrorView> serviceRejected(ServiceRejectedException refused) {
        return answer(HttpStatus.CONFLICT, "SERVICE_REJECTED", refused.getMessage());
    }

    /** The agent never advertised the capability the frame needs. */
    @ExceptionHandler(AgentPolicyUnsupportedException.class)
    ResponseEntity<ErrorView> policyUnsupported(AgentPolicyUnsupportedException refused) {
        return answer(HttpStatus.UNPROCESSABLE_CONTENT, "AGENT_POLICY_UNSUPPORTED", refused.getMessage());
    }

    /** An abort instruction the agent refused, carrying the protocol error code. */
    @ExceptionHandler(CommandAbortRefusedException.class)
    ResponseEntity<ErrorView> abortRefused(CommandAbortRefusedException refused) {
        return answer(HttpStatus.CONFLICT, refused.code().name(), refused.getMessage());
    }

    /** The agent did not answer before the command's deadline; the process may still be running. */
    @ExceptionHandler(CommandTimedOutException.class)
    ResponseEntity<ErrorView> commandTimedOut(CommandTimedOutException timedOut) {
        return answer(HttpStatus.GATEWAY_TIMEOUT, "COMMAND_TIMED_OUT", timedOut.getMessage());
    }

    /** The agent reported it no longer runs this command and its result is gone. */
    @ExceptionHandler(CommandResultLostException.class)
    ResponseEntity<ErrorView> commandResultLost(CommandResultLostException lost) {
        return answer(HttpStatus.GATEWAY_TIMEOUT, "COMMAND_RESULT_LOST", lost.getMessage());
    }

    /** The agent refused to run the command, carrying the reason code and the field it names. */
    @ExceptionHandler(CommandRefusedException.class)
    ResponseEntity<ErrorView> commandRefused(CommandRefusedException refused) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(refused.code(), refused.getMessage(), refused.field()));
    }

    private static ResponseEntity<ErrorView> answer(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ErrorView(code, message));
    }

    /** The error body: the protocol reason code and one sentence. */
    public record ErrorView(String code, String message, String field) {

        public ErrorView(String code, String message) {
            this(code, message, null);
        }
    }
}
