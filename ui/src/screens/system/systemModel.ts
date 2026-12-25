// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { isFailure, unreachableFailure, type Failure } from '../../api/api';

export const SYSTEM_SECTIONS = ['backups', 'certificates', 'settings'] as const;
export type SystemSection = (typeof SYSTEM_SECTIONS)[number];
export type LoadKey = 'info' | 'config' | 'backups' | 'certificates';

/** A settled read is either its value or a Failure; a rejected read is the same fact as an unanswered call. */
export function failureOf(result: PromiseSettledResult<unknown>): Failure {
  if (result.status === 'rejected') {
    return unreachableFailure(result.reason);
  }
  return isFailure(result.value)
    ? result.value
    : unreachableFailure(new Error('the control plane answered with an unexpected shape'));
}

export function systemSectionOf(value: string | undefined): SystemSection {
  return (SYSTEM_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as SystemSection)
    : 'backups';
}
