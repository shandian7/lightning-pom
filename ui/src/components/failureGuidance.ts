// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { CodedCode } from '../api/core';
import type { Sentence } from '../i18n/i18n';

/**
 * The one place a machine code becomes an instruction. The alert component already knows how to show a
 * localized sentence and the contract's technical text; this registry adds the operator's next step and,
 * where it is useful, what remains usable. Codes are typed against CODED, so a renamed code breaks the
 * build here instead of quietly losing its guidance.
 */
export interface FailureGuidance {
  tag: Sentence;
  hint: Sentence;
  scope?: Sentence;
}

type Group = FailureGuidance & { codes: readonly CodedCode[] };

const GROUPS: readonly Group[] = [
  {
    codes: ['NOT_SIGNED_IN', 'CREDENTIALS'],
    tag: { key: 'failure.tag.session' },
    hint: { key: 'failure.hint.signIn' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['CSRF_REQUIRED'],
    tag: { key: 'failure.tag.session' },
    hint: { key: 'failure.hint.csrf' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['TENANT_SUSPENDED'],
    tag: { key: 'failure.tag.tenantSuspended' },
    hint: { key: 'failure.hint.tenantSuspended' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['PASSWORD_CHANGE_REQUIRED'],
    tag: { key: 'failure.tag.session' },
    hint: { key: 'failure.hint.passwordChange' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['WRONG_PASSWORD'],
    tag: { key: 'failure.tag.credential' },
    hint: { key: 'failure.hint.wrongPassword' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['MFA_REQUIRED', 'MFA_ENROLLMENT_REQUIRED', 'MFA_NOT_ENROLLED'],
    tag: { key: 'failure.tag.mfa' },
    hint: { key: 'failure.hint.mfaSetup' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: [
      'MFA_VERIFICATION_REQUIRED',
      'MFA_INVALID',
      'MFA_REPLAYED',
      'MFA_NOT_PENDING',
      'MFA_THROTTLED',
    ],
    tag: { key: 'failure.tag.mfa' },
    hint: { key: 'failure.hint.mfaCode' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['MFA_UNAVAILABLE'],
    tag: { key: 'failure.tag.config' },
    hint: { key: 'failure.hint.mfaKey' },
  },
  {
    codes: ['MFA_ALREADY_ENROLLED', 'MFA_ENROLLMENT_SUPERSEDED'],
    tag: { key: 'failure.tag.mfa' },
    hint: { key: 'failure.hint.mfaEnrollmentState' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['OIDC_UNAVAILABLE', 'SSO_UNAVAILABLE'],
    tag: { key: 'failure.tag.session' },
    hint: { key: 'failure.hint.sso' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['FORBIDDEN', 'SCRIPT_TRIGGER_FORBIDDEN', 'APPROVAL_DENIED'],
    tag: { key: 'failure.tag.permission' },
    hint: { key: 'failure.hint.permission' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['NOT_FOUND', 'PIPELINE_NOT_FOUND', 'BUILD_RELEASE_NOT_FOUND'],
    tag: { key: 'failure.tag.notFound' },
    hint: { key: 'failure.hint.notFound' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: [
      'CONFLICT',
      'PIPELINE_CONFLICT',
      'PIPELINE_IDEMPOTENCY_CONFLICT',
      'PIPELINE_CHAIN_CONFLICT',
      'BUILD_RELEASE_ALREADY_RUNNING',
      'BUILD_RELEASE_ALREADY_FINISHED',
      'BUILD_RELEASE_STILL_RUNNING',
      'BUILD_ROLLBACK_ALREADY_RUNNING',
    ],
    tag: { key: 'failure.tag.conflict' },
    hint: { key: 'failure.hint.conflict' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['PARTIAL_OPERATION'],
    tag: { key: 'failure.tag.partial' },
    hint: { key: 'failure.hint.partial' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['TERMINAL_LIMIT', 'EXEC_LIMIT', 'FILE_MANAGER_BUSY', 'SCRIPT_TRIGGER_THROTTLED'],
    tag: { key: 'failure.tag.capacity' },
    hint: { key: 'failure.hint.capacity' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['PIPELINE_QUEUE_FULL', 'PIPELINE_LIMIT_EXCEEDED', 'PIPELINE_CHAIN_LIMIT'],
    tag: { key: 'failure.tag.capacity' },
    hint: { key: 'failure.hint.pipelineQueue' },
    scope: { key: 'failure.scope.pipeline' },
  },
  {
    codes: ['AGENT_UNREACHABLE', 'DOCKER_SESSION_GONE'],
    tag: { key: 'failure.tag.connection' },
    hint: { key: 'failure.hint.agentOffline' },
    scope: { key: 'failure.scope.machine' },
  },
  {
    codes: ['ASSET_UNREACHABLE'],
    tag: { key: 'failure.tag.connection' },
    hint: { key: 'failure.hint.assetNetwork' },
    scope: { key: 'failure.scope.asset' },
  },
  {
    codes: ['SSH_AUTH_FAILED'],
    tag: { key: 'failure.tag.credential' },
    hint: { key: 'failure.hint.sshCredential' },
    scope: { key: 'failure.scope.asset' },
  },
  {
    codes: ['HOST_KEY_CHANGED'],
    tag: { key: 'failure.tag.security' },
    hint: { key: 'failure.hint.hostKeyChanged' },
    scope: { key: 'failure.scope.asset' },
  },
  {
    codes: ['HOST_KEY_UNPINNED'],
    tag: { key: 'failure.tag.security' },
    hint: { key: 'failure.hint.hostKeyUnpinned' },
    scope: { key: 'failure.scope.asset' },
  },
  {
    codes: ['DOCKER_NOT_SUPPORTED'],
    tag: { key: 'failure.tag.config' },
    hint: { key: 'failure.hint.dockerUnsupported' },
    scope: { key: 'failure.scope.machine' },
  },
  {
    codes: [
      'DOCKER_FAILED',
      'DOCKER_TIMEOUT',
      'SWARM_UNAVAILABLE',
      'SWARM_REJECTED',
      'SERVICE_REJECTED',
    ],
    tag: { key: 'failure.tag.docker' },
    hint: { key: 'failure.hint.docker' },
    scope: { key: 'failure.scope.machine' },
  },
  {
    codes: [
      'BUILD_RUNNER_NO_RUNNER',
      'BUILD_RUNNER_AMBIGUOUS',
      'BUILD_RUNNER_UNKNOWN',
      'BUILD_RUNNER_OFFLINE',
    ],
    tag: { key: 'failure.tag.build' },
    hint: { key: 'failure.hint.buildRunner' },
    scope: { key: 'failure.scope.build' },
  },
  {
    codes: ['BUILD_CONFIG_IN_USE'],
    tag: { key: 'failure.tag.conflict' },
    hint: { key: 'failure.hint.buildConfigInUse' },
    scope: { key: 'failure.scope.build' },
  },
  {
    codes: ['BUILD_RELEASE_NOT_SUCCEEDED'],
    tag: { key: 'failure.tag.build' },
    hint: { key: 'failure.hint.buildReleaseState' },
    scope: { key: 'failure.scope.build' },
  },
  {
    codes: [
      'BUILD_ROLLBACK_UNKNOWN_TARGET',
      'BUILD_ROLLBACK_CONFIRM_MISMATCH',
      'BUILD_ROLLBACK_BACKUP_EXPIRED',
      'BUILD_ROLLBACK_NOTHING_TO_DO',
    ],
    tag: { key: 'failure.tag.build' },
    hint: { key: 'failure.hint.buildRollback' },
    scope: { key: 'failure.scope.build' },
  },
  {
    codes: ['ARTIFACT_EXPIRED'],
    tag: { key: 'failure.tag.build' },
    hint: { key: 'failure.hint.artifactExpired' },
    scope: { key: 'failure.scope.build' },
  },
  {
    codes: ['LOG_CURSOR_INVALID'],
    tag: { key: 'failure.tag.build' },
    hint: { key: 'failure.hint.logCursor' },
    scope: { key: 'failure.scope.build' },
  },
  {
    codes: ['PIPELINE_DISABLED', 'PIPELINE_DAG_DISABLED', 'PIPELINE_CHAIN_DISABLED'],
    tag: { key: 'failure.tag.config' },
    hint: { key: 'failure.hint.pipelineDisabled' },
    scope: { key: 'failure.scope.pipeline' },
  },
  {
    codes: [
      'PIPELINE_GRAPH_INVALID',
      'PIPELINE_CONDITION_INVALID',
      'PIPELINE_FORMAT_UNSUPPORTED',
      'PIPELINE_CHAIN_CYCLE',
      'PIPELINE_CHAIN_INVALID',
      'PIPELINE_TEMPLATE_BINDING_INVALID',
      'STAGE_REF_INVALID',
    ],
    tag: { key: 'failure.tag.pipeline' },
    hint: { key: 'failure.hint.pipelineDefinition' },
    scope: { key: 'failure.scope.pipeline' },
  },
  {
    codes: ['PIPELINE_GRANT_INVALID', 'PIPELINE_GRANT_REQUIRED', 'PIPELINE_GRANT_EXPIRED'],
    tag: { key: 'failure.tag.permission' },
    hint: { key: 'failure.hint.pipelineGrant' },
    scope: { key: 'failure.scope.pipeline' },
  },
  {
    codes: ['PIPELINE_STAGE_NOT_RETRYABLE', 'RUN_NOT_CANCELLABLE', 'APPROVAL_NOT_PENDING'],
    tag: { key: 'failure.tag.pipeline' },
    hint: { key: 'failure.hint.pipelineState' },
    scope: { key: 'failure.scope.pipeline' },
  },
  {
    codes: [
      'INVALID_REQUEST',
      'WRONG_METHOD',
      'WRONG_CONTENT_TYPE',
      'MISSING_PARAMETER',
      'MISSING_PART',
      'MALFORMED_PARAMETER',
      'UNREADABLE_BODY',
      'UNKNOWN_PATH',
    ],
    tag: { key: 'failure.tag.input' },
    hint: { key: 'failure.hint.input' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['UPLOAD_TOO_LARGE'],
    tag: { key: 'failure.tag.input' },
    hint: { key: 'failure.hint.upload' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['NAME_TAKEN', 'TENANT_EXISTS'],
    tag: { key: 'failure.tag.input' },
    hint: { key: 'failure.hint.nameTaken' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['INVITATION_INVALID'],
    tag: { key: 'failure.tag.input' },
    hint: { key: 'failure.hint.invitation' },
    scope: { key: 'failure.scope.account' },
  },
  {
    codes: ['SCRIPT_TRIGGER_REJECTED'],
    tag: { key: 'failure.tag.input' },
    hint: { key: 'failure.hint.scriptTrigger' },
    scope: { key: 'failure.scope.request' },
  },
  {
    codes: ['NOT_DISPATCHABLE'],
    tag: { key: 'failure.tag.machine' },
    hint: { key: 'failure.hint.notDispatchable' },
    scope: { key: 'failure.scope.machine' },
  },
  {
    codes: ['INTERNAL_ERROR'],
    tag: { key: 'failure.tag.system' },
    hint: { key: 'failure.hint.internal' },
    scope: { key: 'failure.scope.system' },
  },
  {
    codes: ['SYSTEM_BACKUP_UNAVAILABLE'],
    tag: { key: 'failure.tag.config' },
    hint: { key: 'failure.hint.systemBackupUnavailable' },
    scope: { key: 'failure.scope.systemBackupUnavailable' },
  },
  {
    codes: ['SYSTEM_BACKUP_UNSUPPORTED'],
    tag: { key: 'failure.tag.config' },
    hint: { key: 'failure.hint.systemBackupUnsupported' },
    scope: { key: 'failure.scope.systemBackupUnavailable' },
  },
  {
    codes: ['SYSTEM_CERTIFICATE_UNAVAILABLE'],
    tag: { key: 'failure.tag.config' },
    hint: { key: 'failure.hint.systemCertificateUnavailable' },
    scope: { key: 'failure.scope.systemCertificateUnavailable' },
  },
];

const BY_CODE = new Map<string, FailureGuidance>(
  GROUPS.flatMap(({ codes, ...guidance }) =>
    codes.map((code): [string, FailureGuidance] => [code, guidance]),
  ),
);

export function guidanceFor(code: string | null): FailureGuidance | undefined {
  return code === null ? undefined : BY_CODE.get(code);
}
