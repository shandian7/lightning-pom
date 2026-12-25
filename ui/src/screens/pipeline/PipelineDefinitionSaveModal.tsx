// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal } from 'antd';
import { t } from '../../i18n/i18n';

/** Names and saves the current definition as a template. */
export function PipelineDefinitionSaveModal(props: {
  open: boolean;
  busy: boolean;
  name: string;
  onNameChange: (name: string) => void;
  onOk: () => void;
  onCancel: () => void;
}) {
  return (
    <Modal
      title={t('pipelines.templates.save')}
      open={props.open}
      onOk={props.onOk}
      confirmLoading={props.busy}
      onCancel={props.onCancel}
    >
      <Input
        value={props.name}
        onChange={(event) => props.onNameChange(event.target.value)}
        placeholder={t('common.name')}
      />
    </Modal>
  );
}
