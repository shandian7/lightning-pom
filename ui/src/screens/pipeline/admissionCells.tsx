// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import type { ReactNode } from 'react';

/** The whole id, copyable and allowed to wrap: a shortened one cannot be pasted where it is needed. */
export function idCell(id: string | null): ReactNode {
  if (id === null) {
    return '—';
  }
  return (
    <Typography.Text code copyable={{ text: id }} style={{ wordBreak: 'break-all' }}>
      {id}
    </Typography.Text>
  );
}
