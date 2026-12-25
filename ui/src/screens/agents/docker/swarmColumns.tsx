// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { EditOutlined, FileTextOutlined } from '@ant-design/icons';
import { Button, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import type { SwarmNodeView, SwarmServiceView, SwarmTaskView } from '../../../api/api';
import { EnumTag } from '../../../components/EnumTag';
import { IdentifierText } from '../../../components/IdentifierText';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { NodeActions } from './SwarmNodeDialogs';

/** Node table columns. */
export function swarmNodeColumns(input: {
  onEdit: (node: SwarmNodeView) => void;
  onRemove: (node: SwarmNodeView) => void;
}): TableProps<SwarmNodeView>['columns'] {
  const { onEdit, onRemove } = input;
  return [
    { title: t('docker.swarm.column.name'), dataIndex: 'name', ellipsis: true },
    { title: t('docker.swarm.column.address'), dataIndex: 'address', width: 180, ellipsis: true },
    {
      title: t('docker.swarm.column.state'),
      dataIndex: 'state',
      width: 120,
      render: (state: string) => <EnumTag domain="swarmNodeState" value={state} />,
    },
    {
      title: t('docker.swarm.column.role'),
      dataIndex: 'role',
      width: 120,
      render: (role: string) => <EnumTag domain="swarmRole" value={role} />,
    },
    {
      title: t('docker.swarm.column.availability'),
      dataIndex: 'availability',
      width: 140,
      render: (availability: string) => (
        <Tag color={availability === 'DRAIN' ? 'warning' : 'default'}>{availability}</Tag>
      ),
    },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 190,
      render: (_: unknown, row: SwarmNodeView) => (
        <NodeActions node={row} onEdit={onEdit} onRemove={onRemove} />
      ),
    },
  ];
}

/** Service table columns. */
export function swarmServiceColumns(input: {
  onLogs: (target: { kind: 'service'; id: string; label: string }) => void;
  onEdit: (service: SwarmServiceView) => void;
  onImage: (service: SwarmServiceView) => void;
  onRemove: (service: SwarmServiceView) => void;
}): TableProps<SwarmServiceView>['columns'] {
  const { onLogs, onEdit, onImage, onRemove } = input;
  return [
    { title: t('docker.swarm.column.name'), dataIndex: 'name', ellipsis: true },
    { title: t('docker.swarm.column.image'), dataIndex: 'image', ellipsis: true },
    { title: t('docker.swarm.column.mode'), dataIndex: 'mode', width: 130 },
    { title: t('docker.swarm.column.replicas'), dataIndex: 'replicas', width: 100 },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 330,
      render: (_: unknown, row: SwarmServiceView) => {
        const editable = row.spec !== null && row.version !== null;
        return (
          <Space size={4}>
            <Button
              size="small"
              icon={<FileTextOutlined />}
              onClick={() => onLogs({ kind: 'service', id: row.id, label: row.name })}
            >
              {t('docker.swarm.action.logs')}
            </Button>
            <Can action="MANAGE_DOCKER_SWARM_SERVICE">
              <Button
                size="small"
                icon={<EditOutlined />}
                disabled={!editable}
                title={editable ? undefined : t('docker.swarm.readbackMissing')}
                onClick={() => onEdit(row)}
              >
                {t('docker.swarm.action.edit')}
              </Button>
            </Can>
            <Can action="MANAGE_DOCKER_SWARM_SERVICE">
              <Button size="small" disabled={row.version === null} onClick={() => onImage(row)}>
                {t('docker.swarm.action.image')}
              </Button>
            </Can>
            <Can action="MANAGE_DOCKER_SWARM_SERVICE">
              <Button size="small" danger onClick={() => onRemove(row)}>
                {t('docker.swarm.action.remove')}
              </Button>
            </Can>
          </Space>
        );
      },
    },
  ];
}

/** Task table columns; service and node ids resolve their names from the loaded rows. */
export function swarmTaskColumns(input: {
  nodes: SwarmNodeView[] | null;
  services: SwarmServiceView[] | null;
  onLogs: (target: { kind: 'task'; id: string; label: string }) => void;
}): TableProps<SwarmTaskView>['columns'] {
  const { nodes, services, onLogs } = input;
  return [
    { title: t('docker.swarm.column.name'), dataIndex: 'name', ellipsis: true },
    {
      title: t('docker.swarm.column.service'),
      dataIndex: 'serviceId',
      ellipsis: true,
      render: (serviceId: string) => (
        <IdentifierText
          id={serviceId}
          label={services?.find((service) => service.id === serviceId)?.name}
          copyable
        />
      ),
    },
    {
      title: t('docker.swarm.column.node'),
      dataIndex: 'nodeId',
      ellipsis: true,
      render: (nodeId: string) => (
        <IdentifierText
          id={nodeId}
          label={nodes?.find((node) => node.id === nodeId)?.name}
          copyable
        />
      ),
    },
    { title: t('docker.swarm.column.desiredState'), dataIndex: 'desiredState', width: 140 },
    {
      title: t('docker.swarm.column.state'),
      dataIndex: 'state',
      width: 120,
      render: (state: string) => <EnumTag domain="swarmTaskState" value={state} />,
    },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 120,
      render: (_: unknown, row: SwarmTaskView) => (
        <Button
          size="small"
          icon={<FileTextOutlined />}
          onClick={() => onLogs({ kind: 'task', id: row.id, label: row.name })}
        >
          {t('docker.swarm.action.logs')}
        </Button>
      ),
    },
  ];
}
