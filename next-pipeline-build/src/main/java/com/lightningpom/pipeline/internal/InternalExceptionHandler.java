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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The internal door's own refusals.
 *
 * <p>A malformed argument is the caller's mistake and says so with a 400, in the error envelope the rest of
 * the platform uses. The order is the same one every domain's advice carries, so this one is consulted
 * ahead of the catch-all rather than tying with it.
 */
@RestControllerAdvice(basePackages = "com.lightningpom.pipeline.internal")
@Order(0)
public class InternalExceptionHandler {

    /** The caller's account may not do this in this tenant: 403, because the request itself was understood. */
    @ExceptionHandler(AuthorizationException.class)
    ResponseEntity<ErrorView> denied(AuthorizationException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView(e.getMessage(), "DENIED"));
    }
}
