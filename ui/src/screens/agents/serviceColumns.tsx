// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Popconfirm, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import {
  restartService,
  startService,
  stopService,
  type ConstantServiceView,
  type Failure,
  type ServiceRunMode,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { StateTags } from './serviceState';

export function serviceColumns(params: {
  busyId: string | null;
  run: (
    service: ConstantServiceView,
    action: () => Promise<true | Failure>,
  ) => void | Promise<void>;
  onEdit: (service: ConstantServiceView) => void;
  onDelete: (service: ConstantServiceView) => void;
  logsLoading: boolean;
  onOpenLogs: (service: ConstantServiceView) => void | Promise<void>;
}): TableProps<ConstantServiceView>['columns'] {
  const { busyId, run, onEdit, onDelete, logsLoading, onOpenLogs } = params;
  return [
    { title: t('services.name'), dataIndex: 'name', key: 'name' },
    {
      title: t('services.mode'),
      dataIndex: 'runMode',
      key: 'runMode',
      render: (mode: ServiceRunMode) => <Tag>{mode}</Tag>,
    },
    {
      title: t('services.state'),
      key: 'state',
      render: (_, service) => <StateTags service={service} />,
    },
    {
      title: t('services.restartCount'),
      key: 'restarts',
      render: (_, service) => service.runtime?.restartCount ?? 0,
    },
    {
      title: t('services.version'),
      dataIndex: 'version',
      key: 'version',
    },
    {
      title: t('common.actions'),
      key: 'actions',
      render: (_, service) => (
        <Space size={4} wrap>
          <Can action="MANAGE_SERVICES">
            <Button
              size="small"
              loading={busyId === service.id}
              onClick={() => void run(service, () => startService(service.id))}
            >
              {t('services.start')}
            </Button>
            <Popconfirm
              title={t('services.stop')}
              okText={t('services.stop')}
              cancelText={t('common.cancel')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void run(service, () => stopService(service.id))}
            >
              <Button size="small" loading={busyId === service.id}>
                {t('services.stop')}
              </Button>
            </Popconfirm>
            <Popconfirm
              title={t('services.restart')}
              okText={t('services.restart')}
              cancelText={t('common.cancel')}
              okButtonProps={{ danger: true }}
              onConfirm={() => void run(service, () => restartService(service.id))}
            >
              <Button size="small" loading={busyId === service.id}>
                {t('services.restart')}
              </Button>
            </Popconfirm>
            <Button
              size="small"
              disabled={service.hasEnvironment}
              title={service.hasEnvironment ? t('services.envEditBlocked') : undefined}
              onClick={() => onEdit(service)}
            >
              {t('common.edit')}
            </Button>
            <Button size="small" danger onClick={() => onDelete(service)}>
              {t('common.delete')}
            </Button>
          </Can>
          <Button size="small" loading={logsLoading} onClick={() => void onOpenLogs(service)}>
            {t('services.logs')}
          </Button>
        </Space>
      ),
    },
  ];
}
