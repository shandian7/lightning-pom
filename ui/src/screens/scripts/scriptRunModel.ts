// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { SecretRefRow } from '../../components/SecretRefRows';

export type RunForm = {
  variables?: string;
  secretRefs?: SecretRefRow[];
  timeoutMillis: number;
};

export type ParsedPairs = { values: Record<string, string> } | { badLine: string };

/** The same KEY=VALUE shape the command screen uses: the first '=' splits, and an empty key is refused. */
export function parsePairs(text: string | undefined): ParsedPairs {
  const values: Record<string, string> = {};
  for (const line of (text ?? '').split('\n').filter((value) => value.length > 0)) {
    const at = line.indexOf('=');
    if (at <= 0) {
      return { badLine: line };
    }
    values[line.slice(0, at)] = line.slice(at + 1);
  }
  return { values };
}
