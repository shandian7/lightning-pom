// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal, Space, Typography } from 'antd';
import { useState } from 'react';
import {
  admitPipelineQueueItem,
  expirePipelineQueueItem,
  isFailure,
  type PipelineQueueItemView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { t } from '../../i18n/i18n';
import { idCell } from './admissionCells';

export function QueueActionModal(props: {
  item: PipelineQueueItemView;
  action: 'admit' | 'expire';
  onClose: () => void;
  onDone: () => void;
}) {
  const onWriteFailure = useReport('pipeline-admission-write');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    setBusy(true);
    const answer =
      props.action === 'admit'
        ? await admitPipelineQueueItem(props.item.id, reason.trim())
        : await expirePipelineQueueItem(props.item.id, reason.trim());
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onDone();
  };
  return (
    <Modal
      title={t(`pipelines.admission.${props.action}`)}
      open
      onOk={() => void submit()}
      onCancel={props.onClose}
      confirmLoading={busy}
      okButtonProps={{ disabled: reason.trim().length === 0 || reason.trim().length > 512 }}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <Typography.Text>
          {props.item.subjectType} · {idCell(props.item.subjectId)}
        </Typography.Text>
        <Input.TextArea
          value={reason}
          onChange={(event) => setReason(event.target.value)}
          maxLength={512}
          rows={3}
          aria-label={t('pipelines.admission.reason')}
          placeholder={t('pipelines.admission.reasonHint')}
        />
      </Space>
    </Modal>
  );
}
