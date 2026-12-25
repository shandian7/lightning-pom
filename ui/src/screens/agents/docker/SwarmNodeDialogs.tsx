// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { DeleteOutlined, EditOutlined } from '@ant-design/icons';
import { Button, Input, Modal, Select, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import type { Agent } from '../../../api/api';
import { removeSwarmNode, updateSwarmNode, type SwarmNodeView } from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';

export function NodeActions(props: {
  node: SwarmNodeView;
  /** Set by a caller that has its own write in flight; the pane itself has none. */
  busy?: boolean;
  onEdit: (node: SwarmNodeView) => void;
  onRemove: (node: SwarmNodeView) => void;
}) {
  const { node, busy = false } = props;
  return (
    <Space size={4}>
      <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
        <Button
          size="small"
          icon={<EditOutlined />}
          disabled={busy}
          onClick={() => props.onEdit(node)}
        >
          {t('docker.swarm.action.edit')}
        </Button>
      </Can>
      <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
        <Button
          size="small"
          danger
          icon={<DeleteOutlined />}
          disabled={busy}
          onClick={() => props.onRemove(node)}
        >
          {t('docker.swarm.action.remove')}
        </Button>
      </Can>
    </Space>
  );
}

/**
 * The Swarm console for one machine. Reads are the three manager lists; writes are the two service-level
 * actions the daily-operations role owns, the owner-only cluster/node lifecycle, and the followed service or
 * task log. A machine that is not a manager answers `SWARM_UNAVAILABLE` on the first read and the operator
 * reads that sentence where the tables would be.
 */

export function NodeEditDialog(props: {
  agent: Agent;
  node: SwarmNodeView | null;
  onClose: () => void;
}) {
  const onFailure = useReport('docker.swarm.node');
  const [availability, setAvailability] = useState('ACTIVE');
  const [role, setRole] = useState('WORKER');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setAvailability(props.node?.availability ?? 'ACTIVE');
    setRole(props.node?.role ?? 'WORKER');
  }, [props.node]);

  const submit = useCallback(async () => {
    if (props.node === null) {
      return;
    }
    setBusy(true);
    const answer = await updateSwarmNode(props.agent.id, props.node.id, { availability, role });
    setBusy(false);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onClose();
  }, [availability, onFailure, props, role]);

  return (
    <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
      <Modal
        title={t('docker.swarm.editNode')}
        open={props.node !== null}
        onCancel={props.onClose}
        confirmLoading={busy}
        okText={t('docker.swarm.save')}
        cancelText={t('common.cancel')}
        onOk={() => void submit()}
      >
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          <Select
            aria-label={t('docker.swarm.column.availability')}
            value={availability}
            onChange={setAvailability}
            style={{ width: '100%' }}
            options={['ACTIVE', 'PAUSE', 'DRAIN'].map((value) => ({ value, label: value }))}
          />
          {availability === 'DRAIN' ? (
            <Typography.Text type="warning">{t('docker.swarm.drainHint')}</Typography.Text>
          ) : null}
          <Select
            aria-label={t('docker.swarm.column.role')}
            value={role}
            onChange={setRole}
            style={{ width: '100%' }}
            options={['WORKER', 'MANAGER'].map((value) => ({ value, label: value }))}
          />
        </Space>
      </Modal>
    </Can>
  );
}

export function NodeRemoveDialog(props: {
  agent: Agent;
  node: SwarmNodeView | null;
  onClose: () => void;
}) {
  const onFailure = useReport('docker.swarm.node');
  const [confirmNodeId, setConfirmNodeId] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setConfirmNodeId('');
  }, [props.node]);

  const submit = useCallback(async () => {
    if (props.node === null) {
      return;
    }
    setBusy(true);
    const answer = await removeSwarmNode(props.agent.id, props.node.id, confirmNodeId.trim());
    setBusy(false);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onClose();
  }, [confirmNodeId, onFailure, props]);

  return (
    <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
      <Modal
        title={t('docker.swarm.removeNode')}
        open={props.node !== null}
        onCancel={props.onClose}
        confirmLoading={busy}
        okButtonProps={{ danger: true, disabled: confirmNodeId.trim() !== (props.node?.id ?? '') }}
        okText={t('docker.action.remove')}
        cancelText={t('common.cancel')}
        onOk={() => void submit()}
      >
        <Space orientation="vertical" size={8} style={{ width: '100%' }}>
          <Typography.Text>
            {t('docker.swarm.removeNodeBody', { id: props.node?.id ?? '' })}
          </Typography.Text>
          <Input
            placeholder={props.node?.id ?? ''}
            value={confirmNodeId}
            onChange={(event) => setConfirmNodeId(event.target.value)}
          />
        </Space>
      </Modal>
    </Can>
  );
}
