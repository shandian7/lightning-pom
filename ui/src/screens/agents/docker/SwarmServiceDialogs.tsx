// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import type { Agent } from '../../../api/api';
import {
  removeSwarmService,
  updateSwarmServiceImage,
  type SwarmServiceView,
} from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';

export function RemoveServiceDialog(props: {
  agent: Agent;
  service: SwarmServiceView | null;
  onClose: () => void;
}) {
  const onFailure = useReport('docker.swarm.remove');
  const [confirmName, setConfirmName] = useState('');
  const [busy, setBusy] = useState(false);
  const service = props.service;

  useEffect(() => {
    setConfirmName('');
  }, [service]);

  const submit = useCallback(async () => {
    if (service === null) {
      return;
    }
    setBusy(true);
    const answer = await removeSwarmService(props.agent.id, service.id, confirmName.trim());
    setBusy(false);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onClose();
  }, [confirmName, onFailure, props, service]);

  return (
    <Can action="MANAGE_DOCKER_SWARM_SERVICE">
      <Modal
        title={t('docker.swarm.removeService')}
        open={service !== null}
        onCancel={props.onClose}
        confirmLoading={busy}
        okButtonProps={{
          danger: true,
          disabled: service === null || confirmName.trim() !== service.name,
        }}
        okText={t('docker.action.remove')}
        cancelText={t('common.cancel')}
        onOk={() => void submit()}
      >
        <Space orientation="vertical" size={8} style={{ width: '100%' }}>
          <Typography.Text>
            {t('docker.swarm.removeServiceBody', { name: service?.name ?? '' })}
          </Typography.Text>
          <Input
            placeholder={service?.name ?? ''}
            value={confirmName}
            onChange={(event) => setConfirmName(event.target.value)}
          />
        </Space>
      </Modal>
    </Can>
  );
}

export function ImageDialog(props: {
  agent: Agent;
  service: SwarmServiceView | null;
  onClose: () => void;
}) {
  const onFailure = useReport('docker.swarm.image');
  const [image, setImage] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setImage(props.service?.image ?? '');
  }, [props.service]);

  const submit = useCallback(async () => {
    if (props.service === null || props.service.version === null) {
      return;
    }
    setBusy(true);
    const answer = await updateSwarmServiceImage(
      props.agent.id,
      props.service.id,
      image.trim(),
      props.service.version,
    );
    setBusy(false);
    if (answer !== true) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onClose();
  }, [image, onFailure, props]);

  return (
    <Can action="MANAGE_DOCKER_SWARM_SERVICE">
      <Modal
        title={t('docker.swarm.action.image')}
        open={props.service !== null}
        onCancel={props.onClose}
        confirmLoading={busy}
        okButtonProps={{ disabled: image.trim() === '' }}
        okText={t('docker.swarm.save')}
        cancelText={t('common.cancel')}
        onOk={() => void submit()}
      >
        <Input
          value={image}
          onChange={(event) => setImage(event.target.value)}
          placeholder="nginx:1.28"
        />
      </Modal>
    </Can>
  );
}
