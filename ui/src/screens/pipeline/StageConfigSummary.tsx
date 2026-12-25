// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Space, Typography } from 'antd';
import type { PipelineStageConfig } from '../../api/api';

/** A stage's config as its readable field list, so the card answers "what does this stage do" without the
 *  operator opening raw JSON. The JSON stays one Collapse away for the audit case. */
export function StageConfigSummary({ config }: { config: PipelineStageConfig }) {
  const entries = Object.entries(config as Record<string, unknown>).filter(
    ([, value]) =>
      value !== undefined &&
      value !== null &&
      value !== '' &&
      !(Array.isArray(value) && value.length === 0),
  );
  if (entries.length === 0) {
    return null;
  }
  return (
    <Space orientation="vertical" size={2} style={{ width: '100%' }}>
      {entries.map(([key, value]) => (
        <Typography.Text key={key} style={{ fontSize: 'var(--lp-font-xs)' }}>
          <Typography.Text code>{key}</Typography.Text>:{' '}
          {typeof value === 'object' ? JSON.stringify(value) : String(value)}
        </Typography.Text>
      ))}
    </Space>
  );
}
