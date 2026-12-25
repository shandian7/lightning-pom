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

import com.lightningpom.core.agent.AgentAlreadyEnrolledException;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.agent.AgentNotFoundException;
import com.lightningpom.core.agent.InvalidAgentPublicKeyException;
import com.lightningpom.core.enroll.EnrollmentCodeRejectedException;
import com.lightningpom.core.pipeline.PipelineChainsDisabledException;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.script.ScriptTriggerForbiddenException;
import com.lightningpom.core.script.ScriptTriggerRejectedException;
import com.lightningpom.core.script.ScriptTriggerThrottledException;
import com.lightningpom.pipeline.core.pipeline.ApprovalDeniedException;
import com.lightningpom.pipeline.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.pipeline.core.pipeline.ArtifactExpiredException;
import com.lightningpom.pipeline.core.pipeline.LogCursorInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelNotAllowedException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainCycleException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainLimitExceededException;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineHookReplayException;
import com.lightningpom.pipeline.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineNameTakenException;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueFullException;
import com.lightningpom.pipeline.core.pipeline.PipelineStageNotRetryableException;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerConflictException;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.platform.controlplane.error.ErrorView;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Pipeline refusals use the existing error envelope and the contract's stable error codes.
 *
 * <p>The {@code @Order(0)} is the same one every domain's advice carries: the catch-all
 * {@code ApiExceptionHandler} sits at the lowest precedence, and an advice without an order of its own would
 * tie with it and lose - which turned every refusal below into an opaque 500.
 */
@RestControllerAdvice
@Order(0)
public class PipelineExceptionHandler {

    /**
     * A code that was never minted, expired or already spent: 401 like a bad password, and the reason is never
     * echoed, so a probe cannot sort "never existed" from "already used". The enrollment route lives in this
     * service, so its refusal mapper does too - the split moved the route here and left the old mapper behind.
     */
    @ExceptionHandler(EnrollmentCodeRejectedException.class)
    ResponseEntity<ErrorView> rejectedEnrollment(EnrollmentCodeRejectedException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView("the enrollment code was not accepted", "ENROLLMENT_CODE_REJECTED"));
    }

    @ExceptionHandler(PipelineNotFoundException.class)
    ResponseEntity<ErrorView> notFound(PipelineNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "PIPELINE_NOT_FOUND"));
    }

    @ExceptionHandler(PipelineNameTakenException.class)
    ResponseEntity<ErrorView> nameTaken(PipelineNameTakenException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler(StageRefInvalidException.class)
    ResponseEntity<ErrorView> invalidStage(StageRefInvalidException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getMessage(), "STAGE_REF_INVALID"));
    }

    @ExceptionHandler(PipelineGraphInvalidException.class)
    ResponseEntity<ErrorView> invalidGraph(PipelineGraphInvalidException e) {
        return ResponseEntity.unprocessableContent().body(new ErrorView(e.getMessage(), "PIPELINE_GRAPH_INVALID"));
    }

    @ExceptionHandler(PipelineConditionInvalidException.class)
    ResponseEntity<ErrorView> invalidCondition(PipelineConditionInvalidException e) {
        return ResponseEntity.unprocessableContent().body(new ErrorView(e.getMessage(), "PIPELINE_CONDITION_INVALID"));
    }

    @ExceptionHandler(PipelineLimitExceededException.class)
    ResponseEntity<ErrorView> limitExceeded(PipelineLimitExceededException e) {
        return ResponseEntity.unprocessableContent().body(new ErrorView(e.getMessage(), "PIPELINE_LIMIT_EXCEEDED"));
    }

    @ExceptionHandler(PipelineFormatUnsupportedException.class)
    ResponseEntity<ErrorView> unsupportedFormat(PipelineFormatUnsupportedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PIPELINE_FORMAT_UNSUPPORTED"));
    }

    @ExceptionHandler(PipelineDagDisabledException.class)
    ResponseEntity<ErrorView> dagDisabled(PipelineDagDisabledException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "PIPELINE_DAG_DISABLED"));
    }

    @ExceptionHandler(PipelineDisabledException.class)
    ResponseEntity<ErrorView> disabled(PipelineDisabledException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "PIPELINE_DISABLED"));
    }

    @ExceptionHandler(PipelineQueueFullException.class)
    ResponseEntity<ErrorView> queueFull(PipelineQueueFullException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "PIPELINE_QUEUE_FULL"));
    }

    @ExceptionHandler(PipelineConflictException.class)
    ResponseEntity<ConflictView> conflict(PipelineConflictException e) {
        ErrorView error = new ErrorView(e.getMessage(), "PIPELINE_CONFLICT");
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ConflictView(error.error(), error.code(), e.activeRunId()));
    }

    @ExceptionHandler(PipelineTriggerConflictException.class)
    ResponseEntity<ErrorView> triggerConflict(PipelineTriggerConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PIPELINE_TRIGGER_CONFLICT"));
    }

    @ExceptionHandler(PipelineStageNotRetryableException.class)
    ResponseEntity<ErrorView> stageNotRetryable(PipelineStageNotRetryableException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PIPELINE_STAGE_NOT_RETRYABLE"));
    }

    @ExceptionHandler(PipelineIdempotencyConflictException.class)
    ResponseEntity<ErrorView> idempotencyConflict(PipelineIdempotencyConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PIPELINE_IDEMPOTENCY_CONFLICT"));
    }

    @ExceptionHandler(PipelineChainConflictException.class)
    ResponseEntity<ErrorView> chainConflict(PipelineChainConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PIPELINE_CHAIN_CONFLICT"));
    }

    @ExceptionHandler(PipelineChainCycleException.class)
    ResponseEntity<ErrorView> chainCycle(PipelineChainCycleException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "PIPELINE_CHAIN_CYCLE"));
    }

    @ExceptionHandler(PipelineChainInvalidException.class)
    ResponseEntity<ErrorView> invalidChain(PipelineChainInvalidException e) {
        return ResponseEntity.unprocessableContent().body(new ErrorView(e.getMessage(), "PIPELINE_CHAIN_INVALID"));
    }

    @ExceptionHandler(PipelineChainLimitExceededException.class)
    ResponseEntity<ErrorView> chainLimit(PipelineChainLimitExceededException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "PIPELINE_CHAIN_LIMIT"));
    }

    @ExceptionHandler(PipelineChainsDisabledException.class)
    ResponseEntity<ErrorView> chainsDisabled(PipelineChainsDisabledException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorView(e.getMessage(), "PIPELINE_CHAIN_DISABLED"));
    }

    @ExceptionHandler(PipelineGrantInvalidException.class)
    ResponseEntity<ErrorView> invalidGrant(PipelineGrantInvalidException e) {
        return ResponseEntity.unprocessableContent().body(new ErrorView(e.getMessage(), "PIPELINE_GRANT_INVALID"));
    }

    @ExceptionHandler(PipelineGrantRequiredException.class)
    ResponseEntity<ErrorView> grantRequired(PipelineGrantRequiredException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView(e.getMessage(), "PIPELINE_GRANT_REQUIRED"));
    }

    @ExceptionHandler(PipelineGrantExpiredException.class)
    ResponseEntity<ErrorView> grantExpired(PipelineGrantExpiredException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView(e.getMessage(), "PIPELINE_GRANT_EXPIRED"));
    }

    @ExceptionHandler(PipelineTemplateBindingInvalidException.class)
    ResponseEntity<ErrorView> invalidTemplateBinding(PipelineTemplateBindingInvalidException e) {
        return ResponseEntity.unprocessableContent()
                .body(new ErrorView(e.getMessage(), "PIPELINE_TEMPLATE_BINDING_INVALID"));
    }

    @ExceptionHandler(ApprovalDeniedException.class)
    ResponseEntity<ErrorView> approvalDenied(ApprovalDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(new ErrorView(e.getMessage(), "APPROVAL_DENIED"));
    }

    @ExceptionHandler(ApprovalNotPendingException.class)
    ResponseEntity<ErrorView> approvalNotPending(ApprovalNotPendingException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "APPROVAL_NOT_PENDING"));
    }

    @ExceptionHandler(PipelineHookReplayException.class)
    ResponseEntity<ErrorView> hookReplay(PipelineHookReplayException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView(e.getMessage(), "PIPELINE_HOOK_REPLAY"));
    }

    @ExceptionHandler(PipelineHookRateLimitException.class)
    ResponseEntity<ErrorView> hookRateLimited(PipelineHookRateLimitException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorView(e.getMessage(), "PIPELINE_HOOK_RATE_LIMITED"));
    }

    @ExceptionHandler(PipelineCancelNotAllowedException.class)
    ResponseEntity<ErrorView> notCancellable(PipelineCancelNotAllowedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "RUN_NOT_CANCELLABLE"));
    }

    @ExceptionHandler(LogCursorInvalidException.class)
    ResponseEntity<ErrorView> invalidCursor(LogCursorInvalidException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getMessage(), "LOG_CURSOR_INVALID"));
    }

    @ExceptionHandler(ArtifactExpiredException.class)
    ResponseEntity<ErrorView> expired(ArtifactExpiredException e) {
        return ResponseEntity.status(HttpStatus.GONE).body(new ErrorView(e.getMessage(), "ARTIFACT_EXPIRED"));
    }

    @ExceptionHandler({AgentAlreadyEnrolledException.class, AgentNameAlreadyTakenException.class})
    ResponseEntity<ErrorView> agentNameTaken(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NAME_TAKEN"));
    }

    @ExceptionHandler(InvalidAgentPublicKeyException.class)
    ResponseEntity<ErrorView> invalidAgentPublicKey(InvalidAgentPublicKeyException e) {
        return ResponseEntity.badRequest().body(new ErrorView(e.getMessage(), "INVALID_AGENT_PUBLIC_KEY"));
    }

    @ExceptionHandler(AgentNotFoundException.class)
    ResponseEntity<ErrorView> agentNotFound(AgentNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorView(e.getMessage(), "NOT_FOUND"));
    }

    @ExceptionHandler(AgentNotDispatchableException.class)
    ResponseEntity<ErrorView> agentNotDispatchable(AgentNotDispatchableException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ErrorView(e.getMessage(), "NOT_DISPATCHABLE"));
    }

    @ExceptionHandler(AgentUnreachableException.class)
    ResponseEntity<ErrorView> agentUnreachable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ErrorView("the agent did not answer", "AGENT_UNREACHABLE"));
    }

    @ExceptionHandler(ScriptTriggerRejectedException.class)
    ResponseEntity<ErrorView> scriptTriggerRejected(ScriptTriggerRejectedException e) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ErrorView(e.getMessage(), "SCRIPT_TRIGGER_REJECTED"));
    }

    @ExceptionHandler(ScriptTriggerForbiddenException.class)
    ResponseEntity<ErrorView> scriptTriggerForbidden(ScriptTriggerForbiddenException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ErrorView(e.getMessage(), "SCRIPT_TRIGGER_FORBIDDEN"));
    }

    @ExceptionHandler(ScriptTriggerThrottledException.class)
    ResponseEntity<ErrorView> scriptTriggerThrottled(ScriptTriggerThrottledException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ErrorView(e.getMessage(), "SCRIPT_TRIGGER_THROTTLED"));
    }

    public record ConflictView(String error, String code, UUID activeRunId) {}
}
