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

import com.lightningpom.asset.controlplane.docker.DockerExecCapacityException;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The docker domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class DockerExceptionHandler {

    /**
     * 429 for the exec registry's own ceilings - the instance's running sessions, or one tenant's share of
     * them. Temporary by construction: some session finishes and the same request lands. The answer carries
     * {@code Retry-After} so a client's backoff is advice the platform gave rather than a guess, and a 400
     * would send the operator looking for a malformed request that does not exist.
     */
    @ExceptionHandler(DockerExecCapacityException.class)
    ResponseEntity<ErrorView> dockerExecCapacity(DockerExecCapacityException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .headers(headers -> headers.set(HttpHeaders.RETRY_AFTER, "30"))
                .body(new ErrorView(e.getMessage(), "EXEC_LIMIT"));
    }

    /**
     * A Docker read that could not be answered. Six reasons, six statuses: a missing capability is a conflict
     * the operator can fix by upgrading the agent, a failed request is the machine's engine being unavailable to
     * us, a timeout is the machine not answering in time, a gone session is the machine having disconnected while
     * the request was in flight, a machine that cannot answer Swarm questions is a conflict the operator can fix
     * by picking the manager, and an engine that refused a Swarm question is the machine's own refusal.
     * Collapsing them into one 500 would hide which happened, and every one of them has a different next step.
     */
    @ExceptionHandler(DockerRejectedException.class)
    ResponseEntity<ErrorView> rejectedDockerRead(DockerRejectedException e) {
        return switch (e.reason()) {
            case NOT_SUPPORTED ->
                ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "DOCKER_NOT_SUPPORTED"));
            case FAILED ->
                ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorView(e.getMessage(), "DOCKER_FAILED"));
            case TIMED_OUT ->
                ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(new ErrorView(e.getMessage(), "DOCKER_TIMEOUT"));
            case SESSION_GONE ->
                ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(new ErrorView(e.getMessage(), "DOCKER_SESSION_GONE"));
            case SWARM_UNAVAILABLE ->
                // This machine is not a Swarm manager: the next step is to pick the manager, not to retry here.
                ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "SWARM_UNAVAILABLE"));
            case SWARM_REJECTED ->
                ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorView(e.getMessage(), "SWARM_REJECTED"));
        };
    }
}
