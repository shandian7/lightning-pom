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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.InvalidAgentPublicKeyException;
import com.lightningpom.core.enroll.EnrollmentCodeRejectedException;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.platform.controlplane.controller.AdviceSupport;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The agent domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class AgentExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AgentExceptionHandler.class);

    @ExceptionHandler(InvalidAgentPublicKeyException.class)
    ResponseEntity<ErrorView> invalidPublicKey(InvalidAgentPublicKeyException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErrorView(e.getMessage(), "INVALID_AGENT_PUBLIC_KEY"));
    }

    @ExceptionHandler(EnrollmentCodeRejectedException.class)
    ResponseEntity<ErrorView> rejectedEnrollment(EnrollmentCodeRejectedException e) {
        // 401, like a bad password: the credential is what this request had, and it was not accepted. The
        // reason the exception carries (unknown, expired, spent) is logged by the caller that raised it and
        // never sent back, so a rejected code cannot be sorted into "never existed" and "already used".
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView("the enrollment code was not accepted", "ENROLLMENT_CODE_REJECTED"));
    }

    /**
     * 409 for a roster row that is not a dispatchable machine: the request was well formed and the row exists,
     * so "unreachable" would be false, and the session's frame guard would answer NOT_SUPPORTED on the wire -
     * the rule said at the wrong layer, with a protocol refusal instead of a reason. Nothing was sent.
     */
    @ExceptionHandler(AgentNotDispatchableException.class)
    ResponseEntity<ErrorView> agentNotDispatchable(AgentNotDispatchableException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NOT_DISPATCHABLE"));
    }

    @ExceptionHandler(AgentUnreachableException.class)
    public ResponseEntity<ErrorView> unreachable() {
        log.warn("the agent did not answer; answering 503 for {}", AdviceSupport.requestLine());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView("the agent did not answer", "AGENT_UNREACHABLE"));
    }

    @ExceptionHandler(AgentNotFoundException.class)
    ResponseEntity<ErrorView> agentNotFound(AgentNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }
}
