// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined } from '@ant-design/icons';
import { Button, Card, Flex, Segmented, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { AiModelType, AiModelView, Page } from '../../api/api';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { MODEL_TYPES } from './aiModelsForm';
import type { ModelPreset } from './presets';

/** The selected provider's model table and the not-yet-added preset catalogue. */
export function AiModelsPanel(props: {
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  columns: TableProps<AiModelView>['columns'];
  page: Page<AiModelView>;
  loading: boolean;
  candidatePresets: ModelPreset[];
  modelTypeFilter: AiModelType | null;
  onModelTypeFilterChange: (filter: AiModelType | null) => void;
  onPageChange: (current: number, size: number) => void;
  onOpenModel: (model: AiModelView | null, preset?: ModelPreset) => void;
}) {
  const {
    platformAdmin,
    canManageTenantModels,
    columns,
    page,
    loading,
    candidatePresets,
    modelTypeFilter,
    onModelTypeFilterChange,
    onPageChange,
    onOpenModel,
  } = props;
  return (
    <Card
      size="small"
      title={t('ai.models.models')}
      extra={
        platformAdmin ? (
          <Button
            size="small"
            type="primary"
            icon={<PlusOutlined />}
            onClick={() => onOpenModel(null)}
          >
            {t('ai.models.addModel')}
          </Button>
        ) : null
      }
    >
      <Typography.Paragraph type="secondary">
        {canManageTenantModels ? t('ai.models.preferenceHint') : t('ai.models.readOnlyTenant')}
      </Typography.Paragraph>
      <ReadableTable<AiModelView>
        tableId="ai-models"
        rowKey="id"
        size="small"
        pagination={false}
        columns={columns}
        reading={page.records}
        loading={loading}
        unreadText={t('common.loading')}
        emptyText={t('ai.models.noModels')}
        tableLayout="auto"
        toolbarExtra={
          <PageBar
            page={page}
            marginTop={0}
            onChange={(current, size) => onPageChange(current, size)}
          />
        }
      />
      {candidatePresets.length > 0 ? (
        <Flex vertical gap={8} className="lp-ai-catalogue">
          <Typography.Text type="secondary">{t('ai.models.catalogueHint')}</Typography.Text>
          <Segmented
            size="small"
            value={modelTypeFilter ?? ''}
            onChange={(value) =>
              onModelTypeFilterChange(value === '' ? null : (value as AiModelType))
            }
            options={[
              { label: t('common.all'), value: '' },
              ...MODEL_TYPES.map((type) => ({
                label: t(`ai.models.type.${type}`),
                value: type,
              })),
            ]}
          />
          <Space wrap>
            {candidatePresets.map((preset) => (
              <Space key={preset.modelName} size={6} align="center">
                <Tag>{t(`ai.models.type.${preset.modelType}`)}</Tag>
                <Typography.Text code>{preset.modelName}</Typography.Text>
                <Button size="small" onClick={() => onOpenModel(null, preset)}>
                  {t('common.add')}
                </Button>
              </Space>
            ))}
          </Space>
        </Flex>
      ) : null}
    </Card>
  );
}
