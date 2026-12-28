// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import type { ReactNode } from 'react';

/**
 * The one way a row names an entity: the readable label is the text, the internal id lives in the
 * tooltip and the copy action. When no label has arrived, the fallback is a short id with the full
 * value one hover away - a 36-character key in a table cell makes every row a paragraph.
 *
 * A caller that has a real name must pass it. `IdentifierText` cannot invent one; the fallback exists
 * so a half-migrated view still reads as "an entity", not as "a wall of hex".
 *
 * The full id rides on the native `title` attribute rather than an antd `Tooltip`: a Tooltip mounts a
 * portal, timers and a resize observer per instance, and a table renders one per row. Native `title`
 * keeps the hover without any of that machinery.
 */
export function IdentifierText(props: {
  id: string | null | undefined;
  label?: string | null | undefined;
  copyable?: boolean | undefined;
  fallback?: ReactNode | undefined;
}): ReactNode {
  const id = props.id?.trim() ?? '';
  if (id === '') {
    return props.fallback ?? '—';
  }
  const label = props.label?.trim() ?? '';
  const copyable = props.copyable === true ? { text: id } : undefined;
  if (label !== '') {
    return (
      <Typography.Text title={id} {...(copyable === undefined ? {} : { copyable })}>
        {label}
      </Typography.Text>
    );
  }
  return (
    <Typography.Text code title={id} {...(copyable === undefined ? {} : { copyable })}>
      {shortId(id)}
    </Typography.Text>
  );
}

/** First eight characters, never the whole key: enough to scan, short enough for a dense column. */
export function shortId(id: string): string {
  return id.length <= 12 ? id : `${id.slice(0, 8)}…`;
}
