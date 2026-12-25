// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  ArrowDownOutlined,
  ArrowUpOutlined,
  DeleteOutlined,
  EditOutlined,
} from '@ant-design/icons';
import { Button, Card, Flex, Popconfirm, Space, Switch, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import {
  deleteAiProvider,
  type AiCheckView,
  type AiModelType,
  type AiModelView,
  type AiProviderView,
  type Failure,
  type Page,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { AiCredentialCard } from './AiCredentialCard';
import { AiModelsPanel } from './AiModelsPanel';
import type { ModelPreset } from './presets';

/** The selected provider's detail column: identity/actions, credential card and model table. */
export function AiProviderDetailCard(props: {
  selected: AiProviderView | null;
  sorted: AiProviderView[];
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  busy: string | null;
  columns: TableProps<AiModelView>['columns'];
  page: Page<AiModelView>;
  loading: boolean;
  credentialKey: string;
  check: AiCheckView | null;
  candidatePresets: ModelPreset[];
  modelTypeFilter: AiModelType | null;
  runWrite: (key: string, action: () => Promise<unknown | Failure>) => Promise<boolean>;
  onToggleProvider: (provider: AiProviderView, enabled: boolean) => Promise<void>;
  onMoveProvider: (provider: AiProviderView, delta: -1 | 1) => Promise<void>;
  onOpenProvider: (provider: AiProviderView | null) => void;
  onCredentialKeyChange: (value: string) => void;
  onSaveCredential: () => Promise<void>;
  onTestCredential: () => Promise<void>;
  onModelTypeFilterChange: (filter: AiModelType | null) => void;
  onPageChange: (current: number, size: number) => void;
  onOpenModel: (model: AiModelView | null, preset?: ModelPreset) => void;
  onNotice: (notice: string) => void;
}) {
  const {
    selected,
    sorted,
    platformAdmin,
    canManageTenantModels,
    busy,
    columns,
    page,
    loading,
    credentialKey,
    check,
    candidatePresets,
    modelTypeFilter,
    runWrite,
    onToggleProvider,
    onMoveProvider,
    onOpenProvider,
    onCredentialKeyChange,
    onSaveCredential,
    onTestCredential,
    onModelTypeFilterChange,
    onPageChange,
    onOpenModel,
    onNotice: setNotice,
  } = props;
  return (
    <Flex vertical gap={12} className="lp-ai-provider-detail">
      {selected === null ? (
        <Card>
          <Typography.Text type="secondary">{t('ai.models.selectProvider')}</Typography.Text>
        </Card>
      ) : (
        <Card
          title={
            <Space wrap>
              <span>{selected.name}</span>
              <Typography.Text type="secondary">{selected.providerCode}</Typography.Text>
              {!selected.enabled ? <Tag>{t('ai.models.providerDisabled')}</Tag> : null}
            </Space>
          }
          extra={
            platformAdmin ? (
              <Space wrap>
                <Switch
                  aria-label={`${t('ai.models.enabledField')}: ${selected.name}`}
                  checked={selected.enabled}
                  onChange={(checked) => void onToggleProvider(selected, checked)}
                />
                <Button
                  size="small"
                  icon={<ArrowUpOutlined />}
                  aria-label={t('ai.models.moveProviderUp')}
                  disabled={sorted.findIndex((item) => item.id === selected.id) <= 0}
                  onClick={() => void onMoveProvider(selected, -1)}
                />
                <Button
                  size="small"
                  icon={<ArrowDownOutlined />}
                  aria-label={t('ai.models.moveProviderDown')}
                  disabled={
                    sorted.findIndex((item) => item.id === selected.id) >= sorted.length - 1
                  }
                  onClick={() => void onMoveProvider(selected, 1)}
                />
                <Button
                  size="small"
                  icon={<EditOutlined />}
                  onClick={() => onOpenProvider(selected)}
                >
                  {t('common.edit')}
                </Button>
                <Popconfirm
                  title={t('ai.models.deleteProviderTitle', { name: selected.name })}
                  description={t('ai.models.deleteProviderBody')}
                  okText={t('ai.models.deleteOk')}
                  cancelText={t('common.rethink')}
                  onConfirm={() =>
                    runWrite(`provider-delete:${selected.id}`, () =>
                      deleteAiProvider(selected.id),
                    ).then((ok) => {
                      if (ok) {
                        setNotice(t('ai.models.deleted'));
                      }
                    })
                  }
                >
                  <Button size="small" danger icon={<DeleteOutlined />}>
                    {t('common.delete')}
                  </Button>
                </Popconfirm>
              </Space>
            ) : null
          }
        >
          <Flex vertical gap={12}>
            <AiCredentialCard
              selected={selected}
              canManageTenantModels={canManageTenantModels}
              credentialKey={credentialKey}
              check={check}
              busy={busy}
              onCredentialKeyChange={onCredentialKeyChange}
              onSaveCredential={onSaveCredential}
              onTestCredential={onTestCredential}
              runWrite={runWrite}
            />
            <AiModelsPanel
              platformAdmin={platformAdmin}
              canManageTenantModels={canManageTenantModels}
              columns={columns}
              page={page}
              loading={loading}
              candidatePresets={candidatePresets}
              modelTypeFilter={modelTypeFilter}
              onModelTypeFilterChange={onModelTypeFilterChange}
              onPageChange={onPageChange}
              onOpenModel={onOpenModel}
            />
          </Flex>
        </Card>
      )}
    </Flex>
  );
}
