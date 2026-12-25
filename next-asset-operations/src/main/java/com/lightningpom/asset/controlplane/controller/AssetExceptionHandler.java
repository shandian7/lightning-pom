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

import com.lightningpom.asset.core.asset.AssetConcurrentUpdateException;
import com.lightningpom.asset.core.asset.AssetFileAccessDeniedException;
import com.lightningpom.asset.core.asset.AssetFileCapacityException;
import com.lightningpom.asset.core.asset.AssetFileConflictException;
import com.lightningpom.asset.core.asset.AssetFileNotFoundException;
import com.lightningpom.asset.core.asset.AssetFilePartialOperationException;
import com.lightningpom.asset.core.asset.AssetNotFoundException;
import com.lightningpom.asset.core.asset.AssetUnreachableException;
import com.lightningpom.asset.core.asset.HostKeyChangedException;
import com.lightningpom.asset.core.asset.InvalidKeyMaterialException;
import com.lightningpom.asset.core.asset.SshAuthFailedException;
import com.lightningpom.asset.core.terminal.HostKeyUnpinnedException;
import com.lightningpom.asset.core.terminal.TerminalCapacityException;
import com.lightningpom.core.asset.AssetNameTakenException;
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
 * The asset domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class AssetExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(AssetExceptionHandler.class);

    /**
     * An extraction that had already written remote files when it failed. Those files cannot be rolled back, so
     * the answer is not one of the caller's refusals: it names how many landed and says 500, because retrying
     * the same request is not automatically safe.
     */
    @ExceptionHandler(AssetFilePartialOperationException.class)
    public ResponseEntity<ErrorView> partialOperation(AssetFilePartialOperationException e) {
        log.warn(
                "a file operation failed after writing {} file(s): {}",
                e.completed(),
                AdviceSupport.boundedForLog(e.getMessage()));
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ErrorView(e.getMessage(), "PARTIAL_OPERATION"));
    }

    @ExceptionHandler(AssetNotFoundException.class)
    ResponseEntity<ErrorView> assetNotFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView("no such asset", "NOT_FOUND"));
    }

    /**
     * A path the host itself says is absent. The same 404 the asset read uses, because a caller's next step is
     * the same: check the name. The detail names the remote path, never the host's own error text.
     */
    @ExceptionHandler(AssetFileNotFoundException.class)
    ResponseEntity<ErrorView> assetFileNotFound(AssetFileNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    /**
     * 403 for the remote account's own filesystem refusal, with the platform's existing {@code FORBIDDEN} code.
     * The sentence says it was the host, not the role - an operator told only "forbidden" would go looking for a
     * grant that would not change the server's permission bits.
     */
    @ExceptionHandler(AssetFileAccessDeniedException.class)
    ResponseEntity<ErrorView> assetFileDenied(AssetFileAccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView(e.getMessage(), "FORBIDDEN"));
    }

    /**
     * 409 for a write whose premise is stale: a digest mismatch, a name that already exists, an unasked-for
     * overwrite. The operator's next step is to read again or choose another name, which is a different answer
     * from "the request was malformed" (400) or "the host refused" (403).
     */
    @ExceptionHandler(AssetFileConflictException.class)
    ResponseEntity<ErrorView> assetFileConflict(AssetFileConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "CONFLICT"));
    }

    @ExceptionHandler(AssetNameTakenException.class)
    ResponseEntity<ErrorView> assetNameTaken(AssetNameTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler(AssetUnreachableException.class)
    ResponseEntity<ErrorView> assetUnreachable(AssetUnreachableException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorView(e.getMessage(), "ASSET_UNREACHABLE"));
    }

    @ExceptionHandler(SshAuthFailedException.class)
    ResponseEntity<ErrorView> sshAuthFailed(SshAuthFailedException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(new ErrorView(e.getMessage(), "SSH_AUTH_FAILED"));
    }

    @ExceptionHandler(HostKeyChangedException.class)
    ResponseEntity<ErrorView> hostKeyChanged(HostKeyChangedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "HOST_KEY_CHANGED"));
    }

    @ExceptionHandler(AssetConcurrentUpdateException.class)
    ResponseEntity<ErrorView> assetConcurrentUpdate(AssetConcurrentUpdateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "CONFLICT"));
    }

    @ExceptionHandler(InvalidKeyMaterialException.class)
    ResponseEntity<ErrorView> invalidKeyMaterial(InvalidKeyMaterialException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getMessage(), "INVALID_REQUEST"));
    }

    @ExceptionHandler(TerminalCapacityException.class)
    ResponseEntity<ErrorView> terminalCapacity(TerminalCapacityException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorView(e.getMessage(), "TERMINAL_LIMIT"));
    }

    /**
     * 503 for the file manager's own staging ceiling or archive slots. Temporary by construction - the other
     * request finishes - so the answer says "later", not "your request was wrong"; a 400 would send the operator
     * looking for a bad path that does not exist.
     */
    @ExceptionHandler(AssetFileCapacityException.class)
    ResponseEntity<ErrorView> assetFileCapacity(AssetFileCapacityException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView(e.getMessage(), "FILE_MANAGER_BUSY"));
    }

    @ExceptionHandler(HostKeyUnpinnedException.class)
    ResponseEntity<ErrorView> hostKeyUnpinned(HostKeyUnpinnedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "HOST_KEY_UNPINNED"));
    }
}
