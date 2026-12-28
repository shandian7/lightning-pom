// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  Failure,
  PipelineTemplatePortableView,
  PipelineTemplateSummaryView,
} from '../../api/api';

/** The instantiate dialog's fields and the row/portable template it is operating on. */
export interface InstantiateForm {
  target: PipelineTemplateSummaryView | null;
  portable: PipelineTemplatePortableView | null;
  instanceName: string;
  bindingValues: Record<string, string>;
  parameterJson: string;
  formError: string | null;
}

export const IDLE_INSTANTIATE: InstantiateForm = {
  target: null,
  portable: null,
  instanceName: '',
  bindingValues: {},
  parameterJson: '{}',
  formError: null,
};

/** Opens the instantiate dialog for one row, clearing any previous bindings and errors. */
export function openedInstantiate(row: PipelineTemplateSummaryView): InstantiateForm {
  return { ...IDLE_INSTANTIATE, target: row, instanceName: `${row.name}-instance` };
}

/** Returns the failure map without one key, keeping the same reference when the key was already absent. */
export function withoutFailure<K extends string>(
  current: Partial<Record<K, Failure>>,
  key: K,
): Partial<Record<K, Failure>> {
  if (current[key] === undefined) return current;
  const next = { ...current };
  delete next[key];
  return next;
}

/** Parses the parameter-values editor as a JSON object; null means the text is not an object. */
export function parseParameterObject(text: string): Record<string, unknown> | null {
  try {
    const parsed: unknown = JSON.parse(text);
    if (parsed == null || Array.isArray(parsed) || typeof parsed !== 'object') return null;
    return parsed as Record<string, unknown>;
  } catch {
    return null;
  }
}
