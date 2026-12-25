// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Space } from 'antd';
import { t } from '../../i18n/i18n';

/** The header actions that follow the active tab: one create per writable domain, and the tab's own refresh. */
export function AlertsExtra(props: {
  tab: string;
  canWriteRules: boolean;
  canWriteChannels: boolean;
  onCreateRule: () => void;
  onCreateChannel: () => void;
  onRefresh: () => void;
}) {
  return (
    <Space>
      {props.tab === 'rules' ? (
        <Button
          type="primary"
          icon={<PlusOutlined />}
          disabled={!props.canWriteRules}
          onClick={props.onCreateRule}
        >
          {t('alerts.action.create')}
        </Button>
      ) : null}
      {props.tab === 'channels' ? (
        <Button
          type="primary"
          icon={<PlusOutlined />}
          disabled={!props.canWriteChannels}
          onClick={props.onCreateChannel}
        >
          {t('alerts.action.createChannel')}
        </Button>
      ) : null}
      <Button icon={<ReloadOutlined />} onClick={props.onRefresh}>
        {t('common.refresh')}
      </Button>
    </Space>
  );
}
