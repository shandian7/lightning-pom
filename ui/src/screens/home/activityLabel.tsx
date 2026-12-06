import { Tooltip } from 'antd';
import type { ReactNode } from 'react';
import { t, type MessageKey } from '../../i18n/i18n';

/**
 * Audit actions are `domain.verb` machine codes (`identity.login`). Each known segment reads in the
 * operator's language; an unknown one stays verbatim rather than disappearing, so a new backend
 * action degrades to readable English/code instead of a blank cell.
 */
const DOMAIN_KEYS = new Set([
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

/**
 * The actor column is whatever the backend recorded - usually an opaque id. Long ids collapse to
 * "operator · prefix" with the full value on hover, so the row stays scannable without losing it.
 */
export function ActorName(props: { actor: string }): ReactNode {
  if (props.actor.length <= 16) {
    return props.actor;
  }
  return (
    <Tooltip title={props.actor}>
      <span className="lp-actor-name">
        {t('chain.actor.fallback')} · {props.actor.slice(0, 8)}…
      </span>
    </Tooltip>
  );
}
