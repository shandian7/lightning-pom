// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { MessageKey } from '../../../i18n/i18n';

/**
 * The pipeline module's enum-to-sentence layer. Every value the control plane returns as a machine token
 * (run status, trigger source, stage kind...) is shown to an operator somewhere; resolving it here keeps one
 * mapping instead of one per component, so a token cannot be Chinese on one screen and raw on another.
 *
 * The keys are built by interpolation, so an unknown token resolves to a catalog miss and renders its own
 * key name rather than `undefined` - the same safety net `t()` already has. Adding a value to the backend
 * means adding one line of catalog text, not a code path.
 */

export function runStatusKey(status: string): MessageKey {
  return `pipelines.status.${status}` as MessageKey;
}

export function stageKindKey(kind: string): MessageKey {
  return `pipelines.stageKind.${kind}` as MessageKey;
}

export function triggerSourceKey(source: string): MessageKey {
  return `pipelines.triggerSource.${source}` as MessageKey;
}

export function executionModeKey(mode: string): MessageKey {
  return `pipelines.executionMode.${mode}` as MessageKey;
}

export function failurePolicyKey(policy: string): MessageKey {
  return `pipelines.failurePolicy.${policy}` as MessageKey;
}

export function runIfKey(runIf: string): MessageKey {
  return `pipelines.runIf.${runIf}` as MessageKey;
}

export function queueStateKey(state: string): MessageKey {
  return `pipelines.queueState.${state}` as MessageKey;
}

export function onLimitKey(policy: string): MessageKey {
  return `pipelines.onLimit.${policy}` as MessageKey;
}

export function onBusyKey(policy: string): MessageKey {
  return `pipelines.onBusy.${policy}` as MessageKey;
}

export function notificationStatusKey(status: string): MessageKey {
  return `pipelines.notificationStatus.${status}` as MessageKey;
}

export function chainEventStateKey(state: string): MessageKey {
  return `pipelines.chainEvent.state.${state}` as MessageKey;
}

export function grantDirectionKey(direction: string): MessageKey {
  return `pipelines.grantDirection.${direction}` as MessageKey;
}

/** The grant scope labels already live in the catalog as `pipelines.grants.scope.*`; this is their
 *  per-value resolver, the same shape as every other enum here. */
export function grantScopeKey(scope: string): MessageKey {
  return `pipelines.grants.scope.${scope}` as MessageKey;
}

export function joinModeKey(mode: string): MessageKey {
  return `pipelines.joinMode.${mode}` as MessageKey;
}

export function retryBackoffKey(backoff: string): MessageKey {
  return `pipelines.retryBackoff.${backoff}` as MessageKey;
}

export function retryOnKey(reason: string): MessageKey {
  return `pipelines.retryOn.${reason}` as MessageKey;
}

export function matrixFailureModeKey(mode: string): MessageKey {
  return `pipelines.matrixFailureMode.${mode}` as MessageKey;
}

export function matrixCollectKey(collect: string): MessageKey {
  return `pipelines.matrixCollect.${collect}` as MessageKey;
}

export function repeatModeKey(mode: string): MessageKey {
  return `pipelines.repeatMode.${mode}` as MessageKey;
}

export function subModeKey(mode: string): MessageKey {
  return `pipelines.subMode.${mode}` as MessageKey;
}

export function outputTypeKey(type: string): MessageKey {
  return `pipelines.outputType.${type}` as MessageKey;
}

export function cancelOutcomeKey(outcome: string): MessageKey {
  return `pipelines.cancelOutcome.${outcome}` as MessageKey;
}

export function approvalDecisionKey(decision: string): MessageKey {
  return `pipelines.approvalDecision.${decision}` as MessageKey;
}

export function approvalStatusKey(status: string): MessageKey {
  return `pipelines.approvalStatus.${status}` as MessageKey;
}

export function artifactStatusKey(status: string): MessageKey {
  return `pipelines.artifactStatus.${status}` as MessageKey;
}

export function bindingResourceTypeKey(resourceType: string): MessageKey {
  return `pipelines.binding.resourceType.${resourceType}` as MessageKey;
}

/** The picker's own invitation, phrased for the slot's resource type - the label beside it already names the
 * type, so the box only has to say where the choice comes from. */
export function bindingPickKey(resourceType: string): MessageKey {
  return `pipelines.binding.pick.${resourceType}` as MessageKey;
}

/**
 * The colour language for every status-like token in the module - run status, stage status, chain event
 * state, queue state, notification status. One table so "is this good, bad, or in flight?" answers the same
 * way on a graph node, a timeline tag and a table cell. Returns an antd Tag colour.
 */
export function statusColor(status: string): string {
  switch (status) {
    case 'SUCCEEDED':
    case 'ADMITTED':
    case 'STARTED':
    case 'SENT':
      return 'success';
    case 'FAILED':
    case 'ABNORMAL':
    case 'DEAD':
      return 'error';
    case 'RUNNING':
      return 'processing';
    case 'PAUSED':
    case 'CANCELLING':
    case 'PARTIAL':
    case 'WAITING_APPROVAL':
    case 'PENDING':
    case 'WAITING':
    case 'CLAIMED':
      return 'warning';
    default:
      return 'default';
  }
}
