// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Segmented, Space, Tooltip, Typography } from 'antd';
import type { LiveReading } from '../../hooks/useLiveRefresh';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { WINDOWS } from './model';

export function HomeHeader(props: {
  windowDays: number;
  loading: boolean;
  lastReadAt: LiveReading['lastReadAt'];
  stale: boolean;
  onWindowChange: (days: number) => void;
  onRefresh: () => Promise<void>;
}) {
  return (
    <div className="lp-page-head">
      <div>
        <span className="lp-page-code">{t('shell.code.home')}</span>
        <Typography.Title level={2} className="lp-page-title">
          {t('nav.home')}
        </Typography.Title>
      </div>
      <Space size={8} wrap>
        <Tooltip title={t('home.windowScope')}>
          <Typography.Text type="secondary" className="lp-page-head-scope">
            {t('home.windowLabel')}
          </Typography.Text>
        </Tooltip>
        <Segmented
          size="small"
          value={props.windowDays}
          onChange={(value) => props.onWindowChange(Number(value))}
          options={WINDOWS.map((days) => ({ label: t('home.window', { days }), value: days }))}
        />
        <ReadStamp lastReadAt={props.lastReadAt} stale={props.stale} />
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={props.loading}
          onClick={() => void props.onRefresh()}
        >
          {t('common.refresh')}
        </Button>
      </Space>
    </div>
  );
}
