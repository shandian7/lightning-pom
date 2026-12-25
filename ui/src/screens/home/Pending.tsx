// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Skeleton } from 'antd';
import type { ReactNode } from 'react';

/**
 * The first read of a card, before its answer lands: a skeleton that holds the card's height, not a spinner
 * and not an empty illustration that later jumps to data. Once loading settles, a still-null read is the
 * caller's own empty / unread state rather than a promise of data.
 */
export function Pending(props: { loading: boolean; rows?: number; children: ReactNode }) {
  if (props.loading) {
    return <Skeleton active title={false} paragraph={{ rows: props.rows ?? 1 }} />;
  }
  return props.children;
}
