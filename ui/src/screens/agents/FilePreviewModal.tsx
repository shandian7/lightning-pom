// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Modal, Typography } from 'antd';
import type { AgentFileText, FileEntry } from '../../api/api';
import { t } from '../../i18n/i18n';
import { humanSize } from './fileBrowserModel';

export function FilePreviewModal(props: {
  preview: { file: FileEntry; view: AgentFileText } | null;
  onClose: () => void;
  onDownload: (entry: FileEntry) => void;
}) {
  const preview = props.preview;
  return (
    <Modal
      open={preview !== null}
      title={preview?.file.path ?? ''}
      width={860}
      onCancel={props.onClose}
      footer={
        preview === null ? null : (
          <Button onClick={() => props.onDownload(preview.file)}>{t('files.download')}</Button>
        )
      }
    >
      {preview?.view.truncated ? (
        <Alert
          type="warning"
          showIcon
          title={t('files.truncated')}
          style={{ marginBottom: 'var(--lp-space-2)' }}
        />
      ) : null}
      {preview?.view.binary ? (
        <Alert type="info" showIcon title={t('files.binary')} />
      ) : (
        <pre style={{ maxHeight: 520, overflow: 'auto', whiteSpace: 'pre-wrap' }}>
          {preview?.view.text ?? ''}
        </pre>
      )}
      <Typography.Text type="secondary">{humanSize(preview?.view.sizeBytes ?? 0)}</Typography.Text>
    </Modal>
  );
}
