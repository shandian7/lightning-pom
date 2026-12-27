// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Input, Modal, Space, Tag, Typography } from 'antd';
import type { ConstantServiceView, ServiceActualState, ServiceHealth } from '../../api/api';
import { t } from '../../i18n/i18n';

export function StateTags(props: { service: ConstantServiceView }) {
  const runtime = props.service.runtime;
  if (runtime === null) {
    return <Tag>{t('services.neverReported')}</Tag>;
  }
  const color = stateColor(runtime.actualState);
  const health = runtime.health ?? 'UNKNOWN';
  return (
    <Space size={4} wrap>
      <Tag {...(color === undefined ? {} : { color })}>{runtime.actualState}</Tag>
      {health !== 'UNKNOWN' ? (
        <Tag
          {...(healthColor(health) === undefined ? {} : { color: healthColor(health) as string })}
        >
          {health}
        </Tag>
      ) : null}
      <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
        {runtime.desiredState}
      </Typography.Text>
      {runtime.pid !== null ? (
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          pid {runtime.pid}
        </Typography.Text>
      ) : null}
      {runtime.lastError !== null ? (
        <Typography.Text type="danger" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {runtime.lastError}
        </Typography.Text>
      ) : null}
      {runtime.probeError !== null ? (
        <Typography.Text type="danger" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {runtime.probeError}
        </Typography.Text>
      ) : null}
    </Space>
  );
}

function stateColor(state: ServiceActualState): string | undefined {
  switch (state) {
    case 'RUNNING':
      return 'green';
    case 'FAILED':
      return 'red';
    case 'STARTING':
    case 'STOPPING':
      return 'blue';
    default:
      return undefined;
  }
}

function healthColor(health: ServiceHealth): string | undefined {
  switch (health) {
    case 'HEALTHY':
      return 'green';
    case 'UNHEALTHY':
      return 'red';
    default:
      return undefined;
  }
}

export function ConfirmServiceNameModal(props: {
  service: ConstantServiceView | null;
  confirmName: string;
  title: string;
  body: string;
  okText: string;
  onName: (value: string) => void;
  onClose: () => void;
  onConfirm: () => Promise<void>;
}) {
  return (
    <Modal
      open={props.service !== null}
      title={props.title}
      onCancel={props.onClose}
      onOk={() => void props.onConfirm()}
      okButtonProps={{ danger: true, disabled: props.confirmName !== props.service?.name }}
      okText={props.okText}
    >
      <Typography.Paragraph>{props.body}</Typography.Paragraph>
      <Input
        value={props.confirmName}
        onChange={(event) => props.onName(event.target.value)}
        placeholder={t('services.confirmName')}
      />
      <Button size="small" type="link" onClick={() => props.onName(props.service?.name ?? '')}>
        {t('services.fillName')}
      </Button>
    </Modal>
  );
}
