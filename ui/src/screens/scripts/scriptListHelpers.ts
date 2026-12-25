// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { Page, ScriptView } from '../../api/api';
import type { ScriptFormValues } from './ScriptForm';

/** Dirty only while the create drawer is open and the operator has typed a field. */
export function scriptDraftDirty(
  creating: boolean,
  draft: Partial<ScriptFormValues> | undefined,
): boolean {
  return (
    creating &&
    (draft?.kind === 'ARGV' ||
      ['name', 'description', 'body', 'defaultArgs'].some((key) => {
        const value = draft?.[key as keyof ScriptFormValues];
        return typeof value === 'string' && value.length > 0;
      }))
  );
}

/** Counts of the library's scripts by kind, for the small pie chart above the table. */
export function scriptKindRows(
  scripts: Page<ScriptView> | null,
): { name: string; value: number }[] {
  const counts = new Map<string, number>();
  for (const script of scripts?.records ?? []) {
    counts.set(script.kind, (counts.get(script.kind) ?? 0) + 1);
  }
  return [...counts.entries()].map(([name, value]) => ({ name, value }));
}
