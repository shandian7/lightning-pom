// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Agent, CommandBatchDispatch } from '../../api/api';

export type DispatchForm = {
  scriptId: string;
  concurrency: number;
  timeoutMinutes: number;
  variables?: Array<{ name: string; value: string }>;
  secrets?: Array<{ name: string; assetId: string }>;
};

function toRecord(
  entries: Array<{ name?: string; value?: string }> | undefined,
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const entry of entries ?? []) {
    const name = entry.name?.trim();
    if (name) {
      out[name] = entry.value ?? '';
    }
  }
  return out;
}

function secretRecord(
  entries: Array<{ name?: string; assetId?: string }> | undefined,
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const entry of entries ?? []) {
    const name = entry.name?.trim();
    if (name) {
      out[name] = entry.assetId?.trim() ?? '';
    }
  }
  return out;
}

/**
 * The request the drawer sends, as a pure function: the selected machines become their ids and the
 * operator's minutes become the milliseconds the backend bounds. Exported so the shape can be asked
 * without driving the antd form.
 */
export function buildBatchDispatch(agents: Agent[], values: DispatchForm): CommandBatchDispatch {
  const variables = toRecord(values.variables);
  const secretRefs = secretRecord(values.secrets);
  return {
    scriptId: values.scriptId,
    agentIds: agents.map((agent) => agent.id),
    concurrency: values.concurrency,
    timeoutMillis: values.timeoutMinutes * 60_000,
    // Omitted rather than empty: the backend distinguishes "no variables" from a malformed map only by not
    // receiving one, and an empty object would be an operator saying something they did not say.
    ...(Object.keys(variables).length > 0 ? { variables } : {}),
    ...(Object.keys(secretRefs).length > 0 ? { secretRefs } : {}),
  };
}

/** Only the fields dispatch reads participate in the draft comparison. */
export function dispatchSnapshot(values: Partial<DispatchForm> | undefined): string {
  return JSON.stringify({
    scriptId: values?.scriptId ?? '',
    concurrency: values?.concurrency === undefined ? 4 : values.concurrency,
    timeoutMinutes: values?.timeoutMinutes === undefined ? 5 : values.timeoutMinutes,
    variables: values?.variables ?? [],
    secrets: values?.secrets ?? [],
  });
}

export const INITIAL_DISPATCH_SNAPSHOT = dispatchSnapshot(undefined);
