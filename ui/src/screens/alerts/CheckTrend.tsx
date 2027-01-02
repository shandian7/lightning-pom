// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useMemo } from 'react';
import { Space, Tag, Typography } from 'antd';
import type { MonitorCheckView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/**
 * A small inline trend of one item's numeric readings. The legend is a block of its own above the plot,
 * never positioned over the curve, so a line running along the top of the plot cannot be covered by it.
 */
export function CheckTrend({ checks }: { checks: MonitorCheckView[] }) {
  const points = useMemo(
    () =>
      [...checks]
        .reverse()
        .filter((check) => check.value !== null && check.value !== undefined)
        .map((check) => ({
          id: check.id,
          at: check.checkedAtEpochMillis,
          value: check.value as number,
          status: check.status,
        })),
    [checks],
  );
  if (points.length === 0) {
    return (
      <Typography.Text type="secondary">{t('alerts.monitor.history.noTrend')}</Typography.Text>
    );
  }
  const values = points.map((point) => point.value);
  const min = Math.min(...values);
  const max = Math.max(...values);
  const span = max - min || 1;
  const width = 560;
  const height = 120;
  const padX = 12;
  const padY = 12;
  const stepX = points.length > 1 ? (width - padX * 2) / (points.length - 1) : 0;
  const coords = points.map((point, index) => ({
    id: point.id,
    x: padX + index * stepX,
    y: padY + (1 - (point.value - min) / span) * (height - padY * 2),
    value: point.value,
    status: point.status,
    at: point.at,
  }));
  const polyline = coords.map((coord) => `${coord.x.toFixed(1)},${coord.y.toFixed(1)}`).join(' ');
  return (
    <Space orientation="vertical" size={8}>
      <Space size={12} wrap>
        <Tag color="blue">{t('alerts.monitor.history.legend.value')}</Tag>
        <Tag color="green">{t('alerts.monitor.history.legend.up')}</Tag>
        <Tag color="red">{t('alerts.monitor.history.legend.down')}</Tag>
      </Space>
      <svg
        viewBox={`0 0 ${width} ${height}`}
        width="100%"
        height={height}
        role="img"
        aria-label={t('alerts.monitor.history.trend')}
      >
        <polyline points={polyline} fill="none" stroke="currentColor" strokeWidth="1.5" />
        {coords.map((coord) => (
          <circle
            key={coord.id}
            cx={coord.x}
            cy={coord.y}
            r={3}
            className={coord.status === 'UP' ? 'lp-trend-up' : 'lp-trend-down'}
          >
            <title>{`${when(coord.at)} · ${coord.value}`}</title>
          </circle>
        ))}
      </svg>
    </Space>
  );
}
