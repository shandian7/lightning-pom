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

import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.LastFullRoleException;
import com.lightningpom.core.security.LastPlatformAdminException;
import com.lightningpom.core.security.PlatformAdminAlreadyExistsException;
import com.lightningpom.core.security.PlatformAdminUserNotFoundException;
import com.lightningpom.core.security.RoleBuiltinException;
import com.lightningpom.core.security.RoleEscalationException;
import com.lightningpom.core.security.RoleNotFoundException;
import com.lightningpom.core.security.RoleSlugTakenException;
import com.lightningpom.core.security.RoleValidationException;
import com.lightningpom.core.security.RoleVersionConflictException;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The security domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class SecurityExceptionHandler {

    @ExceptionHandler(AuthorizationException.class)
    public ResponseEntity<ErrorView> denied(AuthorizationException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView(e.getMessage(), "FORBIDDEN"));
    }

    /**
     * An absent account, role or row the caller's scope cannot see. 404 rather than 403: distinguishing
     * "not yours" from "not there" would answer whether the id exists in somebody else's tenant.
     */
    @ExceptionHandler({
        RoleNotFoundException.class,
        PlatformAdminUserNotFoundException.class,
        RowScopeDeniedException.class
    })
    ResponseEntity<ErrorView> notFound(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    @ExceptionHandler(PlatformAdminAlreadyExistsException.class)
    ResponseEntity<ErrorView> platformAdminExists(PlatformAdminAlreadyExistsException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PLATFORM_ADMIN_ALREADY_EXISTS"));
    }

    @ExceptionHandler(LastPlatformAdminException.class)
    ResponseEntity<ErrorView> lastPlatformAdmin(LastPlatformAdminException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "LAST_PLATFORM_ADMIN"));
    }

    @ExceptionHandler(RoleSlugTakenException.class)
    ResponseEntity<ErrorView> roleSlugTaken(RoleSlugTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "ROLE_SLUG_TAKEN"));
    }

    @ExceptionHandler(RoleBuiltinException.class)
    ResponseEntity<ErrorView> roleBuiltin(RoleBuiltinException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "ROLE_BUILTIN_IMMUTABLE"));
    }

    @ExceptionHandler(RoleVersionConflictException.class)
    ResponseEntity<ErrorView> roleVersion(RoleVersionConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "ROLE_VERSION_CONFLICT"));
    }

    @ExceptionHandler(LastFullRoleException.class)
    ResponseEntity<ErrorView> lastFullRole(LastFullRoleException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "LAST_FULL_ROLE"));
    }

    @ExceptionHandler(RoleEscalationException.class)
    ResponseEntity<ErrorView> roleEscalation(RoleEscalationException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorView(e.getMessage(), "ROLE_ESCALATION"));
    }

    @ExceptionHandler(RoleValidationException.class)
    ResponseEntity<ErrorView> roleValidation(RoleValidationException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorView(e.getMessage(), e.code()));
    }
}
