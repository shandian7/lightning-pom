// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { StopOutlined } from '@ant-design/icons';
import { Button, Input, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { RunningCommand } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { when } from '../../utils/time';

export function runningCommandColumns(params: {
  reason: string;
  onReason: (value: string) => void;
  abortingId: string | null;
  onAbort: (commandId: string) => void | Promise<void>;
}): TableProps<RunningCommand>['columns'] {
  const { reason, onReason, abortingId, onAbort } = params;
  return [
    {
      title: t('common.commandId'),
      dataIndex: 'commandId',
      key: 'commandId',
      render: (id: string) => <IdentifierText id={id} copyable />,
    },
    {
      title: t('agents.running.firstReported'),
      dataIndex: 'firstReportedAtEpochMillis',
      key: 'firstReportedAt',
      render: when,
    },
    {
      title: t('agents.running.reported'),
      dataIndex: 'reportedAtEpochMillis',
      key: 'reportedAt',
      render: when,
    },
    {
      title: t('common.actions'),
      key: 'abort',
      render: (_: unknown, row: RunningCommand) => (
        <Can button="agents.abort">
          <Popconfirm
            title={t('agents.abortConfirm')}
            description={
              <Space orientation="vertical" size={4}>
                <Typography.Text type="secondary">{t('agents.abortConfirmBody')}</Typography.Text>
                <Input
                  placeholder={t('agents.abortReason')}
                  value={reason}
                  onChange={(e) => onReason(e.target.value)}
                  style={{ width: 260 }}
                />
              </Space>
            }
            okText={t('agents.abort')}
            cancelText={t('common.rethink')}
            okButtonProps={{ danger: true }}
            onConfirm={() => void onAbort(row.commandId)}
          >
            <Button
              size="small"
              danger
              icon={<StopOutlined />}
              loading={abortingId === row.commandId}
              disabled={abortingId !== null}
            >
              {t('agents.abort')}
            </Button>
          </Popconfirm>
        </Can>
      ),
    },
  ];
}
