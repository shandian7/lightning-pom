// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { t, type MessageKey } from '../i18n/i18n';

/**
 * Audit actions are `domain.verb` machine codes (`identity.login`). Each known segment reads in the
 * operator's language; an unknown one stays verbatim rather than disappearing, so a new backend
 * action degrades to readable English/code instead of a blank cell.
 *
 * This lives beside the shared display components because Home, the chain card and the own-trail list
 * all render the same audit rows; keeping a copy per screen is how one of them drifts back to the key.
 */
const DOMAIN_KEYS = new Set([
  'ai',
  'identity',
  'session',
  'tenant',
  'agent',
  'asset',
  'script',
  'build',
  'pipeline',
  'registry',
  'alert',
  'audit',
  'org',
  'me',
  'upgrade',
]);
const VERB_KEYS = new Set([
  'login',
  'logout',
  'create',
  'delete',
  'update',
  'select',
  'revoke',
  'silence',
  'resume',
  'rotate',
  'enroll',
  'verify',
]);

export function actionLabel(action: string): string {
  return action
    .split('.')
    .map((segment) => {
      if (DOMAIN_KEYS.has(segment)) {
        return t(`chain.action.domain.${segment}` as MessageKey);
      }
      if (VERB_KEYS.has(segment)) {
        return t(`chain.action.verb.${segment}` as MessageKey);
      }
      return segment;
    })
    .join(' · ');
}
