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

import com.lightningpom.asset.core.script.ScriptNameTakenException;
import com.lightningpom.core.script.ScriptNotFoundException;
import com.lightningpom.core.script.ScriptTriggerForbiddenException;
import com.lightningpom.core.script.ScriptTriggerNameTakenException;
import com.lightningpom.core.script.ScriptTriggerNotFoundException;
import com.lightningpom.core.script.ScriptTriggerRejectedException;
import com.lightningpom.core.script.ScriptTriggerThrottledException;
import com.lightningpom.core.usecase.ScriptConcurrentUpdateException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The script domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class ScriptExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ScriptExceptionHandler.class);

    @ExceptionHandler(ScriptNameTakenException.class)
    ResponseEntity<ErrorView> scriptNameTaken(ScriptNameTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler(ScriptNotFoundException.class)
    ResponseEntity<ErrorView> scriptNotFound(ScriptNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    @ExceptionHandler(ScriptTriggerNotFoundException.class)
    ResponseEntity<ErrorView> scriptTriggerNotFound(ScriptTriggerNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    /**
     * The public door's refusal. Unknown, revoked and expired all arrive here with one sentence: an anonymous
     * caller must not be able to sort tokens by knocking, so the reason stays in the control plane's log.
     */
    @ExceptionHandler(ScriptTriggerRejectedException.class)
    ResponseEntity<ErrorView> scriptTriggerRejected(ScriptTriggerRejectedException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView(e.getMessage(), "SCRIPT_TRIGGER_REJECTED"));
    }

    /** 403, not 401: the token is valid and the caller is known, but the account behind it may not dispatch. */
    @ExceptionHandler(ScriptTriggerForbiddenException.class)
    ResponseEntity<ErrorView> scriptTriggerForbidden(ScriptTriggerForbiddenException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView(e.getMessage(), "SCRIPT_TRIGGER_FORBIDDEN"));
    }

    /** 429: the credential is live and the caller may retry once the row's own interval has elapsed. */
    @ExceptionHandler(ScriptTriggerThrottledException.class)
    ResponseEntity<ErrorView> scriptTriggerThrottled(ScriptTriggerThrottledException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorView(e.getMessage(), "SCRIPT_TRIGGER_THROTTLED"));
    }

    @ExceptionHandler(ScriptTriggerNameTakenException.class)
    ResponseEntity<ErrorView> scriptTriggerNameTaken(ScriptTriggerNameTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler(ScriptConcurrentUpdateException.class)
    ResponseEntity<ErrorView> scriptConcurrentUpdate(ScriptConcurrentUpdateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "CONFLICT"));
    }
}
