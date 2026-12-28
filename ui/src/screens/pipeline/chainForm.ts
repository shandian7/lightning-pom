// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { PipelineChainOnBusy, PipelineChainOnStatus, PipelineChainView } from '../../api/api';

/** The chain editor's form fields, held as one state object so a dialog opens and resets atomically. */
export interface ChainForm {
  grantId: string | null;
  downstreamDefinitionId: string | undefined;
  onStatus: PipelineChainOnStatus;
  whenExpression: string;
  onBusy: PipelineChainOnBusy;
  queueTtlSeconds: number;
  enabled: boolean;
  parameterMapping: string;
}

/** Defaults for a new chain, shared by the editor state and its "new" reset. */
export const NEW_CHAIN_FORM: ChainForm = {
  grantId: null,
  downstreamDefinitionId: undefined,
  onStatus: 'SUCCEEDED',
  whenExpression: '',
  onBusy: 'SKIP',
  queueTtlSeconds: 3600,
  enabled: true,
  parameterMapping: '{}',
};

/** Projects a chain row into editable fields, or returns the new-chain defaults. */
export function chainFormOf(chain: PipelineChainView | 'new'): ChainForm {
  if (chain === 'new') return NEW_CHAIN_FORM;
  return {
    grantId: chain.grantId,
    downstreamDefinitionId: chain.downstreamDefinitionId,
    onStatus: chain.onStatus,
    whenExpression: chain.whenExpression ?? '',
    onBusy: chain.onBusy,
    queueTtlSeconds: chain.queueTtlSeconds,
    enabled: chain.enabled,
    parameterMapping: JSON.stringify(chain.parameterMapping, null, 2),
  };
}

/** Parses the parameter-mapping editor; null means the text is not a flat string-to-string object. */
export function parseParameterMapping(text: string): Record<string, string> | null {
  try {
    const parsed: unknown = JSON.parse(text);
    if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) return null;
    if (Object.values(parsed).some((value) => typeof value !== 'string')) return null;
    return parsed as Record<string, string>;
  } catch {
    return null;
  }
}
