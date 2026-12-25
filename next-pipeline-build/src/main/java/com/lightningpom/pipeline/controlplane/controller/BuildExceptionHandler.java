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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.build.BuildConfigNameTakenException;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseNotFoundException;
import com.lightningpom.core.build.BuildRepositoryInUseException;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.GitRepositoryNotFoundException;
import com.lightningpom.core.build.GitRepositoryTakenException;
import com.lightningpom.core.port.BuildRunnerUnavailableException;
import com.lightningpom.pipeline.core.build.BuildConfigHasRunsException;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildTriggerForbiddenException;
import com.lightningpom.pipeline.core.build.BuildTriggerNameTakenException;
import com.lightningpom.pipeline.core.build.BuildTriggerRejectedException;
import com.lightningpom.pipeline.core.build.BuildTriggerThrottledException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The build domain's HTTP refusal mappings, split out of the former monolithic advice so each
 * domain's status decisions live together. Consulted ahead of the base advice (which keeps the cross-domain
 * grouped handlers, the transport errors and the catch-all); every code is still a string literal the contract
 * generator reads.
 */
@RestControllerAdvice
@Order(0)
public class BuildExceptionHandler {

    /**
     * No runner can take the build: none connected, several without a name, or the named one offline. 409
     * because the caller can resolve it (connect a runner, or name one) - a 503 would say "later" about a
     * request that will never become answerable on its own.
     */
    @ExceptionHandler(BuildRunnerUnavailableException.class)
    ResponseEntity<ErrorView> buildRunnerUnavailable(BuildRunnerUnavailableException e) {
        // One answer per reason, each with its literal code: the contract generator reads string literals, and
        // a code it cannot see is a code the console's witness cannot demand an answer for.
        return switch (e.reason()) {
            case NO_RUNNER ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_RUNNER_NO_RUNNER"));
            case AMBIGUOUS ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_RUNNER_AMBIGUOUS"));
            case UNKNOWN ->
                ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "BUILD_RUNNER_UNKNOWN"));
            case OFFLINE ->
                ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "BUILD_RUNNER_OFFLINE"));
        };
    }

    /** A configuration whose runs are the tenant's history cannot be deleted out from under them. */
    @ExceptionHandler(BuildConfigHasRunsException.class)
    ResponseEntity<ErrorView> buildConfigHasRuns(BuildConfigHasRunsException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "BUILD_CONFIG_IN_USE"));
    }

    /**
     * A release whose premise is not true: the run did not succeed, or it is already being released. 409
     * because the caller can act on both - release a succeeded run, or wait for (or read) the one running -
     * and each reason keeps its own literal code so the console branches on the answer rather than the text.
     */
    @ExceptionHandler(BuildReleaseRefusedException.class)
    ResponseEntity<ErrorView> buildReleaseRefused(BuildReleaseRefusedException e) {
        return switch (e.reason()) {
            case NOT_SUCCEEDED ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_RELEASE_NOT_SUCCEEDED"));
            case ALREADY_RUNNING ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_RELEASE_ALREADY_RUNNING"));
            case ALREADY_FINISHED ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_RELEASE_ALREADY_FINISHED"));
            case NO_SUCH_RELEASE ->
                ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(new ErrorView(e.getMessage(), "BUILD_RELEASE_NOT_FOUND"));
            case RELEASE_STILL_RUNNING ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_RELEASE_STILL_RUNNING"));
            case UNKNOWN_TARGETS ->
                ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(new ErrorView(e.getMessage(), "BUILD_ROLLBACK_UNKNOWN_TARGET"));
            case CONFIRM_MISMATCH ->
                ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(new ErrorView(e.getMessage(), "BUILD_ROLLBACK_CONFIRM_MISMATCH"));
            case ALREADY_ROLLING_BACK ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_ROLLBACK_ALREADY_RUNNING"));
            case ROLLBACK_BACKUP_EXPIRED ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_ROLLBACK_BACKUP_EXPIRED"));
            case NOTHING_TO_ROLL_BACK ->
                ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ErrorView(e.getMessage(), "BUILD_ROLLBACK_NOTHING_TO_DO"));
        };
    }

    /**
     * The bearer-token build trigger (P2#17). Unknown, revoked and expired all answer the same 401 - a caller
     * learns nothing about which part of its token was wrong. A suspended tenant or a creator who lost the
     * right to build is 403; the rate-limit window is 429 with the interval in the message.
     */
    @ExceptionHandler(BuildTriggerRejectedException.class)
    ResponseEntity<ErrorView> buildTriggerRejected(BuildTriggerRejectedException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView(e.getMessage(), "BUILD_TRIGGER_REJECTED"));
    }

    @ExceptionHandler(BuildTriggerForbiddenException.class)
    ResponseEntity<ErrorView> buildTriggerForbidden(BuildTriggerForbiddenException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView(e.getMessage(), "BUILD_TRIGGER_FORBIDDEN"));
    }

    @ExceptionHandler(BuildTriggerThrottledException.class)
    ResponseEntity<ErrorView> buildTriggerThrottled(BuildTriggerThrottledException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorView(e.getMessage(), "BUILD_TRIGGER_THROTTLED"));
    }

    @ExceptionHandler(BuildTriggerNameTakenException.class)
    ResponseEntity<ErrorView> buildTriggerNameTaken(BuildTriggerNameTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "BUILD_TRIGGER_NAME_TAKEN"));
    }

    @ExceptionHandler({
        BuildConfigNameTakenException.class,
        BuildRepositoryInUseException.class,
        GitRepositoryTakenException.class
    })
    ResponseEntity<ErrorView> nameTaken(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler({
        BuildConfigNotFoundException.class,
        BuildRunNotFoundException.class,
        BuildReleaseNotFoundException.class,
        GitRepositoryNotFoundException.class
    })
    ResponseEntity<ErrorView> notFound(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }
}
