// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The operator API's single boundary to the control plane, and the contract's own vocabulary.
 *
 * <p>The contract in docs/API.md describes it: a CSRF token must be taken before any write - and signing in
 * is a write. What an answer means to this console is read from its machine code, with the status underneath
 * as the fallback for answers that carry no code. Every request passes through {@link call}, every refusal
 * through {@link classify}, every write through the CSRF handshake.
 *
 * <p>The routes themselves live in the domain modules beside this file - `session`, `agents`, `assets`,
 * `audit`, `ops`, `transfers`, `tenants`, `me`, `scripts` - and `api.ts` re-exports them as the one
 * facade the screens import.
 */

import type { API_ANSWER_CODES } from './api-contract.generated';
import type { ApiCallPath, ApiErrorCode, ConcretePath, FilterHandledPath } from './routes';
import type { MessageKey, Sentence } from '../i18n/i18n';

export type FailureKind =
  'credentials' | 'csrf' | 'forbidden' | 'throttled' | 'agent' | 'mfa' | 'unreachable' | 'unknown';

export interface Failure {
  kind: FailureKind;
  /** The control plane's own machine code, or null when the answer carried none. Shown, never parsed from text. */
  code: string | null;
  /** One sentence for the operator: the contract's own words when it supplied one, otherwise a catalog key. */
  message: Sentence;
  /** Our sentence underneath it, chosen by the machine code - the line in the operator's own language. */
  detail?: Sentence | undefined;
}

/**
 * The five tenant-scoped lists answer `{items, truncated}` (L3, 2026-11-12). `truncated` is not decoration:
 * a list cut at the control plane's cap must not be shown as if it were complete.
 */
export interface Page<T> {
  records: T[];
  /** How many rows the predicate matches in total, counted by the server rather than estimated. */
  total: number;
  size: number;
  /** One-based, so the console can keep the page it was on when a row is deleted. */
  current: number;
  pages: number;
}

/** The page size the console asks for when nobody has chosen one; the server's own default. */
export const DEFAULT_PAGE_SIZE = 10;

interface CsrfKey {
  token: string;
  headerName: string;
}

interface Answered {
  /** The contract's `error`, shown as it arrived. */
  text: string;
  /** The contract's `code`, which decides which of our sentences this answer gets. */
  code: string | null;
}

export async function answered(response: Response): Promise<Answered> {
  // Read, never parsed: the contract says one sentence can hold two causes, and an unknown path's 404 may
  // arrive with Boot's own document rather than these two fields - which is exactly the answer the fallback
  // below is for.
  try {
    const body = (await response.json()) as { error?: unknown; code?: unknown };
    return {
      text: typeof body.error === 'string' ? body.error : '',
      code: typeof body.code === 'string' ? body.code : null,
    };
  } catch {
    return { text: '', code: null };
  }
}

/**
 * The successful half of an answer. A 200 whose body is not JSON - a proxy's HTML error page, an SPA
 * fallback - used to escape `response.json()` as a `SyntaxError` rather than a {@link Failure}, and every
 * caller had to remember to catch it. Reading it here keeps that one boundary in one place; a body that
 * cannot be parsed is an answer the console cannot use, so it is reported as unreachable.
 */
export async function jsonOrFail(response: Response): Promise<unknown | Failure> {
  try {
    return await response.json();
  } catch {
    return {
      kind: 'unreachable',
      code: null,
      message: { key: 'failure.unreachable' },
      detail: { key: 'failure.nonJson' },
    };
  }
}

/**
 * Every request goes through here, because a fetch that gets no answer at all - nothing listening, DNS gone,
 * connection dropped - rejects with a `TypeError` before a status code exists. The contract has no status for
 * that case, so the distinction is made at the boundary that can still make it: an answered call is classified
 * by its status, an unanswered one is `unreachable`, and neither case leaves the operator with a rejection that
 * only the browser console can see.
 */
/**
 * The one shape every thrown error takes at this boundary. `call` uses it for a transport failure, and the
 * screens' own `await`s use it when a read rejects instead of answering - a rejection is the same fact as an
 * unanswered fetch, and it must reach the operator as a sentence rather than an unhandled promise.
 */
export function unreachableFailure(error: unknown): Failure {
  const reason = error instanceof Error && error.message.length > 0 ? error.message : undefined;
  // The localized sentence leads; the browser's own words (which differ per browser and language) are the
  // evidence and live behind the technical-details disclosure, never as the operator's instruction.
  if (reason === undefined) {
    return { kind: 'unreachable', code: null, message: { key: 'failure.unreachable' } };
  }
  return {
    kind: 'unreachable',
    code: null,
    message: { text: reason },
    detail: { key: 'failure.unreachable' },
  };
}

export async function call(
  path: ApiCallPath,
  init?: RequestInit,
  options?: { timeoutMillis?: number },
): Promise<Response | Failure> {
  // H1 (2026-11-12): a request that never settles leaves the caller's busy flag set forever - a read
  // freezes the refresh loop, a write freezes the button. Every request is timed by default; the few
  // that are legitimately long (command dispatch is synchronous for up to ten minutes, a transfer body
  // is allowed to take its time) opt out explicitly with timeoutMillis: 0. A caller's own signal is
  // combined with the deadline, never replaced by it.
  const timeout = options?.timeoutMillis ?? 15_000;
  const deadline = timeout > 0 ? AbortSignal.timeout(timeout) : undefined;
  const caller = init?.signal ?? undefined;
  const signal =
    deadline === undefined
      ? caller
      : caller === undefined
        ? deadline
        : AbortSignal.any([caller, deadline]);
  try {
    return await fetch(path, {
      credentials: 'same-origin',
      ...init,
      ...(signal === undefined ? {} : { signal }),
    });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'TimeoutError') {
      return {
        kind: 'unreachable',
        code: null,
        message: { key: 'failure.unreachable' },
        detail: { key: 'failure.timeoutDetail', params: { timeout: String(timeout) } },
      };
    }
    const reason = error instanceof Error && error.message.length > 0 ? error.message : undefined;
    if (reason === undefined) {
      return { kind: 'unreachable', code: null, message: { key: 'failure.unreachable' } };
    }
    return {
      kind: 'unreachable',
      code: null,
      message: { text: reason },
      detail: { key: 'failure.unreachable' },
    };
  }
}

function defaultSentence(status: number): Sentence {
  switch (status) {
    case 400:
      return { key: 'failure.badRequest' };
    case 401:
      return { key: 'failure.credentials' };
    case 403:
      return { key: 'failure.forbidden' };
    case 429:
      return { key: 'failure.throttled' };
    case 503:
      // A 503 with no machine code is the deployment or one of its services, not necessarily a machine
      // session. AGENT_UNREACHABLE carries the machine-specific sentence in CODED below.
      return { key: 'failure.unavailable' };
    default:
      return { key: 'failure.status', params: { status } };
  }
}

/**
 * The contract's machine code decides which of our sentences an answer gets.
 *
 * Until now this console read only the status, so four answers that share one status were one sentence: 403
 * covered a role that lacks the permission, a wrong current password, an account that still owes a password
 * change, and a CSRF token that does not pair. 400 covered five shapes, 409 two names, and everything from 405
 * on arrived as "控制面回了 413" - the operator had to read the English contract sentence to learn what to do.
 * `ENROLLMENT_CODE_REJECTED` is deliberately absent: it belongs to the machine's own enrollment route, which
 * this console never calls. An answer with no code at all - Boot's own document, an empty body, anything the
 * container answered before this platform did - still falls through to the status below.
 */
const CODED = {
  NOT_SIGNED_IN: { kind: 'credentials', detail: 'failure.code.notSignedIn' },
  CREDENTIALS: { kind: 'credentials', detail: 'failure.credentials' },
  CSRF_REQUIRED: { kind: 'csrf', detail: 'failure.csrfDetail' },
  TENANT_SUSPENDED: { kind: 'forbidden', detail: 'failure.code.tenantSuspended' },
  CONFLICT: { kind: 'unknown', detail: 'failure.code.conflict' },
  PARTIAL_OPERATION: { kind: 'unknown', detail: 'failure.code.partialOperation' },
  PASSWORD_CHANGE_REQUIRED: { kind: 'forbidden', detail: 'failure.code.passwordChange' },
  MFA_REQUIRED: { kind: 'mfa', detail: 'failure.code.mfaRequired' },
  MFA_INVALID: { kind: 'mfa', detail: 'failure.code.mfaInvalid' },
  MFA_REPLAYED: { kind: 'mfa', detail: 'failure.code.mfaReplayed' },
  MFA_ENROLLMENT_REQUIRED: { kind: 'mfa', detail: 'failure.code.mfaEnrollment' },
  MFA_VERIFICATION_REQUIRED: { kind: 'mfa', detail: 'failure.code.mfaVerifyRequired' },
  MFA_NOT_PENDING: { kind: 'mfa', detail: 'failure.code.mfaNotPending' },
  MFA_THROTTLED: { kind: 'throttled', detail: 'failure.code.mfaThrottled' },
  OIDC_UNAVAILABLE: { kind: 'unreachable', detail: 'failure.code.oidcUnavailable' },
  SSO_UNAVAILABLE: { kind: 'unreachable', detail: 'failure.code.ssoUnavailable' },
  MFA_UNAVAILABLE: { kind: 'unknown', detail: 'failure.code.mfaUnavailable' },
  MFA_ALREADY_ENROLLED: { kind: 'unknown', detail: 'failure.code.mfaAlreadyEnrolled' },
  MFA_ENROLLMENT_SUPERSEDED: { kind: 'mfa', detail: 'failure.code.mfaEnrollmentSuperseded' },
  MFA_NOT_ENROLLED: { kind: 'unknown', detail: 'failure.code.mfaNotEnrolled' },
  WRONG_PASSWORD: { kind: 'forbidden', detail: 'failure.code.wrongPassword' },
  FORBIDDEN: { kind: 'forbidden', detail: 'failure.forbidden' },
  AGENT_UNREACHABLE: { kind: 'agent', detail: 'failure.noAgentSession' },
  ASSET_UNREACHABLE: { kind: 'unknown', detail: 'failure.code.assetUnreachable' },
  HOST_KEY_CHANGED: { kind: 'unknown', detail: 'failure.code.hostKeyChanged' },
  HOST_KEY_UNPINNED: { kind: 'unknown', detail: 'failure.code.hostKeyUnpinned' },
  NOT_FOUND: { kind: 'unknown', detail: 'failure.code.notFound' },
  SSH_AUTH_FAILED: { kind: 'unknown', detail: 'failure.code.sshAuthFailed' },
  TERMINAL_LIMIT: { kind: 'unknown', detail: 'failure.code.terminalLimit' },
  EXEC_LIMIT: { kind: 'throttled', detail: 'failure.code.execLimit' },
  NOT_DISPATCHABLE: { kind: 'unknown', detail: 'failure.code.notDispatchable' },
  DOCKER_NOT_SUPPORTED: { kind: 'agent', detail: 'failure.code.dockerNotSupported' },
  DOCKER_FAILED: { kind: 'agent', detail: 'failure.code.dockerFailed' },
  DOCKER_TIMEOUT: { kind: 'unknown', detail: 'failure.code.dockerTimeout' },
  DOCKER_SESSION_GONE: { kind: 'agent', detail: 'failure.code.dockerSessionGone' },
  SWARM_UNAVAILABLE: { kind: 'agent', detail: 'failure.code.swarmUnavailable' },
  SWARM_REJECTED: { kind: 'agent', detail: 'failure.code.swarmRejected' },
  SERVICE_REJECTED: { kind: 'agent', detail: 'failure.code.serviceRejected' },
  SCRIPT_TRIGGER_REJECTED: { kind: 'credentials', detail: 'failure.code.scriptTriggerRejected' },
  SCRIPT_TRIGGER_FORBIDDEN: { kind: 'forbidden', detail: 'failure.code.scriptTriggerForbidden' },
  SCRIPT_TRIGGER_THROTTLED: { kind: 'throttled', detail: 'failure.code.scriptTriggerThrottled' },
  FILE_MANAGER_BUSY: { kind: 'throttled', detail: 'failure.code.fileManagerBusy' },
  BUILD_CONFIG_IN_USE: { kind: 'unknown', detail: 'failure.code.buildConfigInUse' },
  BUILD_RUNNER_NO_RUNNER: { kind: 'unknown', detail: 'failure.code.buildRunnerNoRunner' },
  BUILD_RUNNER_AMBIGUOUS: { kind: 'unknown', detail: 'failure.code.buildRunnerAmbiguous' },
  BUILD_RUNNER_UNKNOWN: { kind: 'unknown', detail: 'failure.code.buildRunnerUnknown' },
  BUILD_RUNNER_OFFLINE: { kind: 'unknown', detail: 'failure.code.buildRunnerOffline' },
  BUILD_RELEASE_NOT_SUCCEEDED: { kind: 'unknown', detail: 'failure.code.buildReleaseNotSucceeded' },
  BUILD_RELEASE_ALREADY_RUNNING: {
    kind: 'unknown',
    detail: 'failure.code.buildReleaseAlreadyRunning',
  },
  BUILD_RELEASE_ALREADY_FINISHED: {
    kind: 'unknown',
    detail: 'failure.code.buildReleaseAlreadyFinished',
  },
  BUILD_RELEASE_NOT_FOUND: { kind: 'unknown', detail: 'failure.code.buildReleaseNotFound' },
  BUILD_RELEASE_STILL_RUNNING: { kind: 'unknown', detail: 'failure.code.buildReleaseStillRunning' },
  BUILD_ROLLBACK_UNKNOWN_TARGET: {
    kind: 'unknown',
    detail: 'failure.code.buildRollbackUnknownTarget',
  },
  BUILD_ROLLBACK_CONFIRM_MISMATCH: {
    kind: 'unknown',
    detail: 'failure.code.buildRollbackConfirmMismatch',
  },
  BUILD_ROLLBACK_ALREADY_RUNNING: {
    kind: 'unknown',
    detail: 'failure.code.buildRollbackAlreadyRunning',
  },
  BUILD_ROLLBACK_BACKUP_EXPIRED: {
    kind: 'unknown',
    detail: 'failure.code.buildRollbackBackupExpired',
  },
  BUILD_ROLLBACK_NOTHING_TO_DO: {
    kind: 'unknown',
    detail: 'failure.code.buildRollbackNothingToDo',
  },
  ARTIFACT_EXPIRED: { kind: 'unknown', detail: 'failure.code.artifactExpired' },
  LOG_CURSOR_INVALID: { kind: 'unknown', detail: 'failure.code.logCursorInvalid' },
  PIPELINE_CONFLICT: { kind: 'unknown', detail: 'failure.code.pipelineConflict' },
  PIPELINE_IDEMPOTENCY_CONFLICT: { kind: 'unknown', detail: 'failure.code.pipelineConflict' },
  PIPELINE_DISABLED: { kind: 'unknown', detail: 'failure.code.pipelineDisabled' },
  PIPELINE_GRAPH_INVALID: { kind: 'unknown', detail: 'failure.code.pipelineGraphInvalid' },
  PIPELINE_CONDITION_INVALID: { kind: 'unknown', detail: 'failure.code.pipelineConditionInvalid' },
  PIPELINE_FORMAT_UNSUPPORTED: {
    kind: 'unknown',
    detail: 'failure.code.pipelineFormatUnsupported',
  },
  PIPELINE_DAG_DISABLED: { kind: 'unknown', detail: 'failure.code.pipelineDagDisabled' },
  PIPELINE_LIMIT_EXCEEDED: { kind: 'unknown', detail: 'failure.code.pipelineLimitExceeded' },
  PIPELINE_QUEUE_FULL: { kind: 'unknown', detail: 'failure.code.pipelineQueueFull' },
  PIPELINE_STAGE_NOT_RETRYABLE: {
    kind: 'unknown',
    detail: 'failure.code.pipelineStageNotRetryable',
  },
  PIPELINE_CHAIN_CONFLICT: { kind: 'unknown', detail: 'failure.code.pipelineChainConflict' },
  PIPELINE_CHAIN_CYCLE: { kind: 'unknown', detail: 'failure.code.pipelineChainCycle' },
  PIPELINE_CHAIN_INVALID: { kind: 'unknown', detail: 'failure.code.pipelineChainInvalid' },
  PIPELINE_CHAIN_LIMIT: { kind: 'unknown', detail: 'failure.code.pipelineChainLimit' },
  PIPELINE_CHAIN_DISABLED: { kind: 'unknown', detail: 'failure.code.pipelineChainDisabled' },
  PIPELINE_GRANT_INVALID: { kind: 'unknown', detail: 'failure.code.pipelineGrantInvalid' },
  PIPELINE_GRANT_REQUIRED: { kind: 'forbidden', detail: 'failure.code.pipelineGrantRequired' },
  PIPELINE_GRANT_EXPIRED: { kind: 'forbidden', detail: 'failure.code.pipelineGrantExpired' },
  PIPELINE_TEMPLATE_BINDING_INVALID: {
    kind: 'unknown',
    detail: 'failure.code.pipelineTemplateBindingInvalid',
  },
  PIPELINE_NOT_FOUND: { kind: 'unknown', detail: 'failure.code.notFound' },
  APPROVAL_DENIED: { kind: 'forbidden', detail: 'failure.code.approvalDenied' },
  APPROVAL_NOT_PENDING: { kind: 'unknown', detail: 'failure.code.approvalNotPending' },
  RUN_NOT_CANCELLABLE: { kind: 'unknown', detail: 'failure.code.runNotCancellable' },
  STAGE_REF_INVALID: { kind: 'unknown', detail: 'failure.code.stageRefInvalid' },
  INTERNAL_ERROR: { kind: 'unknown', detail: 'failure.code.internalError' },
  UPLOAD_TOO_LARGE: { kind: 'unknown', detail: 'failure.code.uploadTooLarge' },
  NAME_TAKEN: { kind: 'unknown', detail: 'failure.code.nameTaken' },
  ROLE_ESCALATION: { kind: 'forbidden', detail: 'failure.code.roleEscalation' },
  ROLE_SLUG_TAKEN: { kind: 'unknown', detail: 'failure.code.roleSlugTaken' },
  ROLE_BUILTIN_IMMUTABLE: { kind: 'unknown', detail: 'failure.code.roleBuiltinImmutable' },
  ROLE_VERSION_CONFLICT: { kind: 'unknown', detail: 'failure.code.roleVersionConflict' },
  LAST_FULL_ROLE: { kind: 'forbidden', detail: 'failure.code.lastFullRole' },
  PLATFORM_ADMIN_ALREADY_EXISTS: {
    kind: 'unknown',
    detail: 'failure.code.platformAdminAlreadyExists',
  },
  LAST_PLATFORM_ADMIN: { kind: 'forbidden', detail: 'failure.code.lastPlatformAdmin' },
  TENANT_EXISTS: { kind: 'unknown', detail: 'failure.code.tenantExists' },
  INVALID_REQUEST: { kind: 'unknown', detail: 'failure.code.invalidRequest' },
  INVITATION_INVALID: { kind: 'unknown', detail: 'failure.code.invitationInvalid' },
  WRONG_METHOD: { kind: 'unknown', detail: 'failure.code.wrongMethod' },
  WRONG_CONTENT_TYPE: { kind: 'unknown', detail: 'failure.code.wrongContentType' },
  MISSING_PARAMETER: { kind: 'unknown', detail: 'failure.code.missingParameter' },
  MISSING_PART: { kind: 'unknown', detail: 'failure.code.missingPart' },
  MALFORMED_PARAMETER: { kind: 'unknown', detail: 'failure.code.malformedParameter' },
  UNREADABLE_BODY: { kind: 'unknown', detail: 'failure.code.unreadableBody' },
  UNKNOWN_PATH: { kind: 'unknown', detail: 'failure.code.unknownPath' },
  MCP_SERVER_NOT_FOUND: { kind: 'unknown', detail: 'failure.code.mcpServerNotFound' },
  MODEL_TOOLS_UNSUPPORTED: { kind: 'unknown', detail: 'failure.code.modelToolsUnsupported' },
  MCP_CACHE_LIMIT: { kind: 'unknown', detail: 'failure.code.mcpCacheLimit' },
  TOOL_SCHEMA_UNSUPPORTED: { kind: 'unknown', detail: 'failure.code.toolSchemaUnsupported' },
  SYSTEM_BACKUP_UNAVAILABLE: {
    kind: 'unknown',
    detail: 'failure.code.systemBackupUnavailable',
  },
  SYSTEM_BACKUP_UNSUPPORTED: {
    kind: 'unknown',
    detail: 'failure.code.systemBackupUnsupported',
  },
  SYSTEM_CERTIFICATE_UNAVAILABLE: {
    kind: 'unknown',
    detail: 'failure.code.systemCertificateUnavailable',
  },
} satisfies Record<string, { kind: FailureKind; detail: MessageKey }>;

/**
 * Codes the scan behind `api-contract.generated.ts` cannot see: these are emitted by the servlet-level
 * contract handlers, the parameter binder and the advice's status-to-code table as string literals outside
 * the ErrorView form that gate reads. Named here because a key list nobody bounds drifts silently; a code
 * that later moves into the scanned shape leaves this union - and the witness below holds that promise
 * against the compile, so the leaving is not optional. `SSO_UNAVAILABLE` is the advice's `codeFor` answer
 * for a declared 502/503/504 - the bind-start route's "IdP unreachable" travels as exactly that.
 */
type LocallyEmittedCode =
  | 'NOT_SIGNED_IN'
  | 'CSRF_REQUIRED'
  | 'PASSWORD_CHANGE_REQUIRED'
  | 'MFA_ENROLLMENT_REQUIRED'
  | 'MFA_VERIFICATION_REQUIRED'
  | 'MFA_INVALID'
  | 'MFA_REPLAYED'
  | 'MALFORMED_PARAMETER'
  | 'SSO_UNAVAILABLE'
  | 'TENANT_SUSPENDED';

/** Every code with a hand-written sentence; the guidance registry is bounded by the same set. */
export type CodedCode = keyof typeof CODED;
type CodedKey = CodedCode;
type ContractCode = (typeof API_ANSWER_CODES)[number] | LocallyEmittedCode;

/**
 * Compile-time witness that every key of {@link CODED} is a code the contract actually sends. The
 * console reads the generated module instead of restating it, so when a code is renamed on the
 * control plane and the module is regenerated, the stale key stops compiling right here instead of
 * falling through to the status branch at runtime. Exported so the witness itself is never shaken
 * off as an unused local.
 */
export const codedKeysAreContractCodes: Exclude<CodedKey, ContractCode> extends never
  ? true
  : ['coded keys the contract does not send: ', Exclude<CodedKey, ContractCode>] = true;

/**
 * The codes the generated list carries that {@link CODED} deliberately does not map. The enrollment
 * one belongs to the machine's own enrollment route, which this console never calls, and
 * `BUILD_HOOK_REJECTED` belongs to the public webhook door: that caller is a git service, not
 * an operator at this console, so there is no screen here to word the refusal for. Registered here so
 * the reverse witness below can demand, for every other code the contract sends, either an entry in
 * {@link CODED} or a name on this list - a new exemption is a decision written down, never a silent
 * fall-through to the status branch. The build screen maps the runner, configuration-in-use
 * and release codes itself.
 */
type DeliberatelyUnmappedCode =
  | 'BUILD_HOOK_REJECTED'
  | 'PIPELINE_HOOK_REPLAY'
  | 'PIPELINE_HOOK_RATE_LIMITED'
  // The trigger panel still uses the phase-two PUT /triggers/cron|hook routes; the v2 POST/PATCH/DELETE
  // resource routes travel in the contract but have no button in this console yet.
  | 'PIPELINE_TRIGGER_CONFLICT'
  // P2#17's bearer-token build trigger has no console UI yet (the door is called by CI); the four codes
  // travel in the contract and fall through to the status branch until a trigger panel is built.
  | 'BUILD_TRIGGER_REJECTED'
  | 'BUILD_TRIGGER_FORBIDDEN'
  | 'BUILD_TRIGGER_THROTTLED'
  | 'BUILD_TRIGGER_NAME_TAKEN'
  | 'ENROLLMENT_CODE_REJECTED'
  // Machine enrollment validates the presented SPKI before spending its code; this console never calls
  // that route, so the code travels in the contract without a screen-specific sentence here.
  | 'INVALID_AGENT_PUBLIC_KEY'
  // The build hook's public door is called by external CI, not this console. A replay answer is for the
  // sender's operator, and no screen here would show it.
  | 'BUILD_HOOK_REPLAYED';
/**
 * The reverse direction of the witness above, the one it lacked for a round: the generated list
 * growing a code this console neither maps nor registers used to compile clean and fall through to
 * the status branch at runtime, where the operator sees a shapeless refusal and nothing anywhere
 * reddens. Now the compile breaks until the new code is mapped in {@link CODED} or registered in
 * {@link DeliberatelyUnmappedCode} with the reason the existing entry carries.
 */
export const contractCodesAreMappedOrRegistered: Exclude<
  (typeof API_ANSWER_CODES)[number],
  CodedKey | DeliberatelyUnmappedCode
> extends never
  ? true
  : [
      'contract codes this console neither maps nor registers: ',
      Exclude<(typeof API_ANSWER_CODES)[number], CodedKey | DeliberatelyUnmappedCode>,
    ] = true;

/**
 * The exit the local union promised and never had a machine for: these four names are outside the
 * scanned shape only while the generated list cannot see them. The day one starts travelling
 * inside an ErrorView answer it appears there, and staying in {@link LocallyEmittedCode} becomes a
 * false claim about where the code is emitted from - so the compile breaks until the name leaves
 * the union.
 */
export const locallyEmittedCodesAreOutsideTheScannedShape: Extract<
  LocallyEmittedCode,
  (typeof API_ANSWER_CODES)[number]
> extends never
  ? true
  : [
      'locally emitted codes the scan now sees - remove them from this union: ',
      Extract<LocallyEmittedCode, (typeof API_ANSWER_CODES)[number]>,
    ] = true;

/**
 * The protocol's own ErrorCode names travel in an ErrorView when the machine itself refuses (abort and
 * transfer refusals, docs/API.md §1). The three that are also answer codes are already mapped by
 * {@link CODED}; the rest keep the machine's own sentence and are classified by status, so they get no
 * hand-written detail. Registered here rather than ignored: a code added to the protocol has to be
 * mapped in CODED or named below with its reason, or the compile stops.
 */
type ProtocolCodeWithoutSentence = Exclude<ApiErrorCode, CodedKey>;

type DeliberatelyUnmappedProtocolCode =
  // Not a refusal at all, and never sent as one.
  | 'OK'
  // The advice answers INTERNAL_ERROR / NOT_SIGNED_IN, both of which CODED maps.
  | 'INTERNAL'
  | 'UNAUTHORIZED'
  // The agent handshake's version refusal never reaches an operator screen.
  | 'UNSUPPORTED_PROTOCOL_VERSION'
  // Machine refusals: their contract sentence is shown as it arrived and the status names the outcome.
  | 'CANCELLED'
  | 'NOT_SUPPORTED'
  | 'RATE_LIMITED'
  | 'TIMEOUT'
  | 'TOO_LARGE'
  | 'NO_SUCH_FILE';

export const protocolCodesAreMappedOrRegistered: Exclude<
  ProtocolCodeWithoutSentence,
  DeliberatelyUnmappedProtocolCode
> extends never
  ? true
  : [
      'protocol codes this console neither maps nor registers: ',
      Exclude<ProtocolCodeWithoutSentence, DeliberatelyUnmappedProtocolCode>,
    ] = true;

/**
 * The reverse half of the filter-path exemption: if `/api/v1/logout` ever becomes a controller mapping,
 * the generated list will carry it and the hand-written exemption in `routes.ts` becomes a duplicate
 * claim about who owns the path. The compile stops until the exemption is removed.
 */
export const filterPathsAreOutsideTheGeneratedRoutes: Extract<
  FilterHandledPath,
  ConcretePath
> extends never
  ? true
  : [
      'filter-handled paths the generator now sees - remove them from routes.ts: ',
      Extract<FilterHandledPath, ConcretePath>,
    ] = true;

/** Lookup for a code that came off the wire: guarded, because the wire can carry what we never mapped. */
function codedEntry(code: string): { kind: FailureKind; detail: MessageKey } | undefined {
  return Object.hasOwn(CODED, code) ? CODED[code as CodedKey] : undefined;
}
function kindOfStatus(status: number): FailureKind {
  switch (status) {
    case 401:
      return 'credentials';
    case 403:
      return 'forbidden';
    case 429:
      return 'throttled';
    // An unlabelled 503 is a service-level outage, not proof that a machine has no session. AGENT_UNREACHABLE
    // carries the machine-specific kind and sentence in CODED; without that code, the generic service sentence
    // is the only claim the console can safely make.
    case 503:
      return 'unknown';
    default:
      return 'unknown';
  }
}

export function classify(response: Response, answer: Answered): Failure {
  const coded = answer.code === null ? undefined : codedEntry(answer.code);
  // Our sentence: the code's when the contract named one, the status's when it did not.
  const ours: Sentence =
    coded === undefined ? defaultSentence(response.status) : { key: coded.detail };
  return {
    kind: coded === undefined ? kindOfStatus(response.status) : coded.kind,
    code: answer.code,
    // The contract's own words when it had any - ours are not a translation of them and do not replace them.
    message: answer.text.length > 0 ? { text: answer.text } : ours,
    // Only when the title is already someone else's sentence: two identical lines tell the operator nothing.
    ...(answer.text.length > 0 ? { detail: ours } : {}),
  };
}

export async function takeCsrfKey(): Promise<CsrfKey | Failure> {
  const response = await call('/api/v1/csrf');
  if (isFailure(response)) {
    return response;
  }
  if (!response.ok) {
    return classify(response, await answered(response));
  }
  // Every write starts here, so a body that is not JSON must become a Failure rather than a SyntaxError
  // that escapes write() and lands as an unhandled rejection on a screen with no catch.
  const body = await jsonOrFail(response);
  if (isFailure(body)) {
    return body;
  }
  return body as CsrfKey;
}

// Every write takes a fresh CSRF token. This is a deliberate contract, not an oversight: the sign-in recovery
// path and the API tests assert a token per write, and the 403 recovery already covers a rotated token. The
// 2026-11-20 audit evaluated caching the token to save one round trip and rejected it — the saving is marginal
// next to the write's own I/O, and a cache would change the per-write contract the recovery logic relies on.
export async function write(
  method: 'POST' | 'PUT' | 'PATCH' | 'DELETE',
  path: ApiCallPath,
  payload?: unknown,
  options?: { timeoutMillis?: number; signal?: AbortSignal },
): Promise<Response | Failure> {
  const key = await takeCsrfKey();
  if (isFailure(key)) {
    return key;
  }
  return await call(
    path,
    {
      method,
      headers: { 'Content-Type': 'application/json', [key.headerName]: key.token },
      ...(payload === undefined ? {} : { body: JSON.stringify(payload) }),
      ...(options?.signal === undefined ? {} : { signal: options.signal }),
    },
    options,
  );
}

export async function post(
  path: ApiCallPath,
  payload: unknown,
  options?: { timeoutMillis?: number; signal?: AbortSignal },
): Promise<Response | Failure> {
  return await write('POST', path, payload, options);
}

export function isFailure(answer: unknown): answer is Failure {
  return typeof answer === 'object' && answer !== null && 'kind' in answer;
}

/** The default limit is the server's own default, so it is omitted; only a widened window names it (L3). */
export function pageUrl(base: string, current: number, size: number): ApiCallPath {
  return (
    current === 1 && size === DEFAULT_PAGE_SIZE ? base : `${base}?current=${current}&size=${size}`
  ) as ApiCallPath;
}

/**
 * Adds the optional search fragment to a paged read. A blank query is no query at all, so an unfiltered
 * page keeps the exact same path it always had.
 */
export function withQuery(path: ApiCallPath, query?: string): ApiCallPath {
  const needle = query?.trim();
  if (needle === undefined || needle === '') {
    return path;
  }
  const separator = String(path).includes('?') ? '&' : '?';
  return `${path}${separator}q=${encodeURIComponent(needle)}` as ApiCallPath;
}

export async function noContent(response: Response | Failure): Promise<true | Failure> {
  if (isFailure(response)) {
    return response;
  }
  return response.ok ? true : classify(response, await answered(response));
}
