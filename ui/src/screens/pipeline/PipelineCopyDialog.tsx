// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal } from 'antd';
import { t } from '../../i18n/i18n';

/** The copy-name dialog for a pipeline definition row. */
export function PipelineCopyDialog(props: {
  open: boolean;
  name: string;
  busy: boolean;
  onNameChange: (value: string) => void;
  onOk: () => void;
  onCancel: () => void;
}) {
  const { open, name, busy, onNameChange, onOk, onCancel } = props;
  return (
    <Modal
      title={t('pipelines.copy')}
      open={open}
      onOk={onOk}
      confirmLoading={busy}
      onCancel={onCancel}
    >
      <Input value={name} onChange={(event) => onNameChange(event.target.value)} />
    </Modal>
  );
}
