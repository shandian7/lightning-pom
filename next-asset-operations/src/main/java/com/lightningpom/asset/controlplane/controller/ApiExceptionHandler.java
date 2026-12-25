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

import com.lightningpom.asset.controlplane.docker.DockerExecNotFoundException;
import com.lightningpom.asset.controlplane.docker.DockerPullNotFoundException;
import com.lightningpom.asset.controlplane.transfer.UploadTooLargeException;
import com.lightningpom.asset.core.command.CommandBatchNotFoundException;
import com.lightningpom.asset.core.command.CommandRunNotFoundException;
import com.lightningpom.asset.core.service.ServiceNameTakenException;
import com.lightningpom.asset.core.service.ServiceNotFoundException;
import com.lightningpom.core.agent.AgentAlreadyEnrolledException;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.docker.DockerRegistryNotFoundException;
import com.lightningpom.core.docker.DockerRegistryTakenException;
import com.lightningpom.core.identity.LoginNameAlreadyTakenException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The asset-operations domain's grouped refusal mappings. The transport-error and catch-all handlers live in
 * {@code BaseApiExceptionHandler} (next-platform-starter) and are shared by every service; this advice keeps
 * the asset, docker, command and service refusals that only this process can raise.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class ApiExceptionHandler {

    @ExceptionHandler({
        AgentAlreadyEnrolledException.class,
        AgentNameAlreadyTakenException.class,
        LoginNameAlreadyTakenException.class
    })
    ResponseEntity<ErrorView> nameAlreadyTaken(RuntimeException e) {
        // 409, not 401 and not 500: the code was good, the caller is entitled to ask, and the answer is that
        // this machine is already managed. A raw unique-violation would have made it a 500 and buried the one
        // actionable fact -- revoke the old row first.
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    /**
     * The spool's own upload ceiling. The container's limit is the shared base advice's handler; answering
     * one as 413 and the other as 500 would make the pair look like two different failures, so both say 413
     * with the byte limit in the body.
     */
    @ExceptionHandler(UploadTooLargeException.class)
    public ResponseEntity<ErrorView> tooLarge(UploadTooLargeException e) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(new ErrorView(e.getMessage(), "UPLOAD_TOO_LARGE"));
    }

    /**
     * A registry id or host the caller's tenant does not have, a pull that named a host nobody recorded, or an
     * exec session outside this instance's tenant/machine/container scope. 404 with the same code as every other
     * absent object: the next step is to check the name, and a session belonging to somebody else must not be
     * distinguishable from one that never existed.
     */
    @ExceptionHandler({
        DockerRegistryNotFoundException.class,
        CommandRunNotFoundException.class,
        CommandBatchNotFoundException.class,
        DockerPullNotFoundException.class,
        DockerExecNotFoundException.class,
        ServiceNotFoundException.class
    })
    ResponseEntity<ErrorView> registryNotFound(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    /** The host is the handle, so a second row for it is a name clash, answered like the other ones. */
    @ExceptionHandler({DockerRegistryTakenException.class, ServiceNameTakenException.class})
    ResponseEntity<ErrorView> registryTaken(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }
}
