package com.lightningpom.controlplane.controller;

import com.lightningpom.controlplane.error.ErrorView;
import com.lightningpom.core.pipeline.ApprovalDeniedException;
import com.lightningpom.core.pipeline.ApprovalNotPendingException;
import com.lightningpom.core.pipeline.ArtifactExpiredException;
import com.lightningpom.core.pipeline.LogCursorInvalidException;
import com.lightningpom.core.pipeline.PipelineCancelNotAllowedException;
import com.lightningpom.core.pipeline.PipelineChainConflictException;
import com.lightningpom.core.pipeline.PipelineChainCycleException;
import com.lightningpom.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.core.pipeline.PipelineChainLimitExceededException;
import com.lightningpom.core.pipeline.PipelineChainsDisabledException;
import com.lightningpom.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDisabledException;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineGrantExpiredException;
import com.lightningpom.core.pipeline.PipelineGrantInvalidException;
import com.lightningpom.core.pipeline.PipelineGrantRequiredException;
import com.lightningpom.core.pipeline.PipelineGraphInvalidException;
import com.lightningpom.core.pipeline.PipelineHookRateLimitException;
import com.lightningpom.core.pipeline.PipelineHookReplayException;
import com.lightningpom.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineNameTakenException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineQueueFullException;
import com.lightningpom.core.pipeline.PipelineStageNotRetryableException;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import com.lightningpom.core.pipeline.PipelineTriggerConflictException;
import com.lightningpom.core.pipeline.StageRefInvalidException;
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
        return ResponseEntity.unprocessableEntity().body(new ErrorView(e.getMessage(), "PIPELINE_GRAPH_INVALID"));
    }

    @ExceptionHandler(PipelineConditionInvalidException.class)
    ResponseEntity<ErrorView> invalidCondition(PipelineConditionInvalidException e) {
        return ResponseEntity.unprocessableEntity().body(new ErrorView(e.getMessage(), "PIPELINE_CONDITION_INVALID"));
    }

    @ExceptionHandler(PipelineLimitExceededException.class)
    ResponseEntity<ErrorView> limitExceeded(PipelineLimitExceededException e) {
        return ResponseEntity.unprocessableEntity().body(new ErrorView(e.getMessage(), "PIPELINE_LIMIT_EXCEEDED"));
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
        return ResponseEntity.unprocessableEntity().body(new ErrorView(e.getMessage(), "PIPELINE_CHAIN_INVALID"));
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
        return ResponseEntity.unprocessableEntity().body(new ErrorView(e.getMessage(), "PIPELINE_GRANT_INVALID"));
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
        return ResponseEntity.unprocessableEntity()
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

    public record ConflictView(String error, String code, UUID activeRunId) {}
}
