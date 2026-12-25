// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Modal, Space, Tag } from 'antd';
import type { AlertRuleView } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';

export type RulePreview = {
  rule: AlertRuleView;
  complete: boolean;
  candidates: Record<string, unknown>[];
};

/**
 * What a rule would fire on, evaluated by the backend's shared predicate core. The screen adds no
 * evaluation of its own - it only shows the answer, and says so when the walk stopped early.
 */
export function PreviewModal(props: { preview: RulePreview | null; onClose: () => void }) {
  const preview = props.preview;
  return (
    <Modal
      title={t('alerts.previewTitle', { name: preview?.rule.name ?? '' })}
      open={preview !== null}
      onCancel={props.onClose}
      footer={null}
      width={720}
    >
      {preview !== null ? (
        <Space orientation="vertical" size={8} style={{ width: '100%' }}>
          {!preview.complete ? (
            <Alert type="warning" showIcon title={t('alerts.previewIncomplete')} />
          ) : null}
          <ReadableTable
            tableUi={false}
            rowKey={(row) => String(row.targetKey)}
            size="small"
            pagination={false}
            scroll={{ x: 530 }}
            reading={preview.candidates}
            emptyText={t('alerts.previewEmpty')}
            columns={[
              { title: t('alerts.column.target'), dataIndex: 'targetKey', ellipsis: true },
              { title: t('alerts.column.value'), dataIndex: 'value', width: 100 },
              { title: t('alerts.column.threshold'), dataIndex: 'threshold', width: 120 },
              {
                title: t('alerts.column.verdict'),
                dataIndex: 'verdict',
                width: 110,
                render: (value: string) => (
                  <Tag color={value === 'TRUE' ? 'red' : value === 'UNKNOWN' ? 'orange' : 'green'}>
                    {value}
                  </Tag>
                ),
              },
            ]}
          />
        </Space>
      ) : null}
    </Modal>
  );
}
