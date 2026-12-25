// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { ReactNode } from 'react';
import { t } from '../i18n/i18n';

/**
 * The actor column is whatever the backend recorded - a readable display name once the API carries one,
 * otherwise an opaque id. A long id collapses to "operator · prefix" with the full value on hover, so
 * the row stays scannable without losing the handle support may need.
 *
 * Like `IdentifierText`, the full value uses the native `title` attribute: this renders once per table
 * row, and an antd `Tooltip` per row is a stall waiting to happen.
 */
export function ActorName(props: { actor: string; displayName?: string | null }): ReactNode {
  if (props.actor.length === 0) {
    return '—';
  }
  const displayName = props.displayName?.trim() ?? '';
  if (displayName !== '') {
    return <span title={props.actor}>{displayName}</span>;
  }
  if (props.actor.length <= 16) {
    return props.actor;
  }
  return (
    <span className="lp-actor-name" title={props.actor}>
      {t('chain.actor.fallback')} · {props.actor.slice(0, 8)}…
    </span>
  );
}
