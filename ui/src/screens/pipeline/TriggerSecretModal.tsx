// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Input, Modal, Space, Typography } from 'antd';
import { t } from '../../i18n/i18n';

export function TriggerSecretModal(props: {
  secret: string | null;
  secretCopied: boolean;
  onCopied: () => void;
  onClose: () => void;
}) {
  return (
    <Modal
      title={t('pipelines.triggers.secret')}
      open={props.secret != null}
      footer={
        <Space>
          <Button
            disabled={props.secret == null}
            onClick={() => {
              if (props.secret == null) return;
              void navigator.clipboard?.writeText(props.secret).then(() => props.onCopied());
            }}
          >
            {props.secretCopied ? t('common.copied') : t('pipelines.secret.copy')}
          </Button>
          <Button onClick={props.onClose}>{t('common.close')}</Button>
        </Space>
      }
      onCancel={props.onClose}
    >
      <Alert
        type="warning"
        title={t('pipelines.triggers.secretWarning')}
        style={{ marginBottom: 'var(--lp-space-3)' }}
      />
      <Input.TextArea
        value={props.secret ?? ''}
        readOnly
        autoSize={{ minRows: 3, maxRows: 5 }}
        aria-label={t('pipelines.triggers.secret')}
      />
      <Typography.Text type="secondary">{t('pipelines.triggers.signature')}</Typography.Text>
    </Modal>
  );
}
