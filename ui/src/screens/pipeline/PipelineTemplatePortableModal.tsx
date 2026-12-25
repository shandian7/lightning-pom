// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Collapse, Empty, Input, Modal, Space, Typography } from 'antd';
import type { PipelineTemplatePortableView, PipelineTemplateResourceType } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { bindingResourceTypeKey } from './i18n/labels';
import { bindingSlots } from './templateBindings';

export function PipelineTemplatePortableModal(props: {
  portable: PipelineTemplatePortableView | null;
  onClose: () => void;
}) {
  const { portable, onClose } = props;
  return (
    <Modal
      title={t('pipelines.templates.portable')}
      open={portable != null}
      footer={<Button onClick={onClose}>{t('common.close')}</Button>}
      onCancel={onClose}
      width={760}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {portable ? (
          <>
            <Typography.Text>
              {t('pipelines.templates.portableSummary', {
                stages: portable.stages.length,
                slots: bindingSlots(portable).length,
              })}
            </Typography.Text>
            <ReadableTable
              tableUi={false}
              size="small"
              rowKey="placeholder"
              reading={bindingSlots(portable)}
              emptyText={<Empty description={t('pipelines.templates.bindingsEmpty')} />}
              pagination={false}
              columns={[
                {
                  title: t('common.name'),
                  dataIndex: 'placeholder',
                  render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
                },
                {
                  title: t('pipelines.field.kindLabel'),
                  dataIndex: 'resourceType',
                  render: (value: PipelineTemplateResourceType) => t(bindingResourceTypeKey(value)),
                },
              ]}
            />
          </>
        ) : null}
        <Collapse
          size="small"
          items={[
            {
              key: 'json',
              label: t('pipelines.orchestration.jsonDetails'),
              children: (
                <Input.TextArea
                  value={JSON.stringify(portable, null, 2)}
                  readOnly
                  autoSize={{ minRows: 8, maxRows: 20 }}
                  aria-label={t('pipelines.templates.portable')}
                />
              ),
            },
          ]}
        />
      </Space>
    </Modal>
  );
}
