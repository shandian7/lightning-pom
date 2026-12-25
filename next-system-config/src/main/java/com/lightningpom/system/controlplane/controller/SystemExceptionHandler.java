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
package com.lightningpom.system.controlplane.controller;

import com.lightningpom.platform.controlplane.error.ErrorView;
import com.lightningpom.system.core.system.SystemBackupUnavailableException;
import com.lightningpom.system.core.system.SystemBackupUnsupportedException;
import com.lightningpom.system.core.system.SystemCertificateUnavailableException;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The system domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class SystemExceptionHandler {

    @ExceptionHandler(SystemBackupUnavailableException.class)
    public ResponseEntity<ErrorView> backupUnavailable(SystemBackupUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView(e.getMessage(), "SYSTEM_BACKUP_UNAVAILABLE"));
    }

    @ExceptionHandler(SystemBackupUnsupportedException.class)
    public ResponseEntity<ErrorView> backupUnsupported(SystemBackupUnsupportedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "SYSTEM_BACKUP_UNSUPPORTED"));
    }

    @ExceptionHandler(SystemCertificateUnavailableException.class)
    public ResponseEntity<ErrorView> certificateUnavailable(SystemCertificateUnavailableException e) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView(e.getMessage(), "SYSTEM_CERTIFICATE_UNAVAILABLE"));
    }
}
