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
package com.lightningpom.platform.controlplane.controller;

import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.CommandAbortRefusedException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import com.lightningpom.protocol.ErrorCode;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The command domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class CommandExceptionHandler {

    /**
     * An abort this platform cannot deliver: the agent never advertised the capability, or the command was
     * dispatched by another instance. Both are the caller's answer to read, not a 500 - the second one is the
     * documented limit of aborting without a command ledger.
     */
    @ExceptionHandler(CommandAbortRefusedException.class)
    public ResponseEntity<ErrorView> abortRefused(CommandAbortRefusedException e) {
        return AdviceSupport.refusedTo("abort", e.code(), e.getMessage());
    }

    /**
     * A V2 dispatch aimed at a machine that never declared local execution roots. The caller asked for a
     * root-scoped command and the agent cannot honour it; answering NOT_SUPPORTED names the missing
     * capability rather than reporting a transport failure or a server error. There is no fallback frame to
     * fall back to, so an old machine is told what it needs rather than given a weaker answer.
     */
    @ExceptionHandler(AgentPolicyUnsupportedException.class)
    public ResponseEntity<ErrorView> agentPolicyUnsupported(AgentPolicyUnsupportedException e) {
        return AdviceSupport.refusedTo("command", ErrorCode.NOT_SUPPORTED, e.getMessage());
    }

    @ExceptionHandler(FileTransferRejectedException.class)
    public ResponseEntity<ErrorView> refused(FileTransferRejectedException e) {
        return AdviceSupport.refusedTo("transfer", e.code(), e.getMessage());
    }
}
