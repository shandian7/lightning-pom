// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { t } from '../../i18n/i18n';

export type TriggerForm = {
  name: string;
  agentId: string;
  variables?: string;
  minIntervalSeconds?: number;
  expiresAt?: string;
};

/**
 * One {@code name=value} per line. The parser refuses a line without a name rather than skipping it: a typo
 * that silently dropped a parameter would leave a door running with a value nobody meant to send.
 */
export function parseVariables(text: string): Record<string, string> {
  const out: Record<string, string> = {};
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    if (line === '') {
      continue;
    }
    const split = line.indexOf('=');
    if (split <= 0) {
      throw new Error(t('scripts.triggers.variablesBad', { line }));
    }
    const name = line.slice(0, split).trim();
    const value = line.slice(split + 1);
    if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(name)) {
      throw new Error(t('scripts.triggers.variablesBad', { line }));
    }
    out[name] = value;
  }
  return out;
}
