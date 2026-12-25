// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  ArrowDownOutlined,
  ArrowUpOutlined,
  DeleteOutlined,
  EditOutlined,
} from '@ant-design/icons';
import { Button, Popconfirm, Space, Switch, Tag } from 'antd';
import type { TableProps } from 'antd';
import { useMemo } from 'react';
import { deleteAiModel, type AiModelType, type AiModelView, type Failure } from '../../api/api';
import { t } from '../../i18n/i18n';
import type { ModelPreset } from './presets';

export interface AiModelColumnsArgs {
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  busy: string | null;
  providerModels: AiModelView[];
  togglePlatformModel: (model: AiModelView, enabled: boolean) => Promise<void>;
  changePreference: (
    model: AiModelView,
    patch: { enabled?: boolean; isDefault?: boolean },
  ) => Promise<void>;
  moveModel: (model: AiModelView, delta: -1 | 1) => Promise<void>;
  openModel: (model: AiModelView | null, preset?: ModelPreset) => void;
  runWrite: (
    key: string,
    action: () => Promise<unknown | Failure>,
    onFailure?: (failure: Failure) => void,
  ) => Promise<boolean>;
  setNotice: (notice: string | null) => void;
}

/** The model table's columns, kept out of the screen body and parameterised by its handlers. */
export function useAiModelColumns(args: AiModelColumnsArgs): TableProps<AiModelView>['columns'] {
  const {
    platformAdmin,
    canManageTenantModels,
    busy,
    providerModels,
    togglePlatformModel,
    changePreference,
    moveModel,
    openModel,
    runWrite,
    setNotice,
  } = args;
  return useMemo<TableProps<AiModelView>['columns']>(
    () => [
      {
        title: t('ai.models.displayName'),
        dataIndex: 'displayName',
        key: 'displayName',
        render: (value: string, row: AiModelView) => (
          <Space size={6} wrap>
            <span>{value}</span>
            {row.isDefault ? <Tag color="green">{t('ai.models.default')}</Tag> : null}
            {!row.usable ? <Tag>{t('ai.models.unusable')}</Tag> : null}
          </Space>
        ),
      },
      { title: t('ai.models.modelName'), dataIndex: 'modelName', key: 'modelName' },
      {
        title: t('ai.models.modelType'),
        dataIndex: 'modelType',
        key: 'modelType',
        render: (value: AiModelType) => t(`ai.models.type.${value}`),
      },
      {
        title: t('ai.models.platformEnabled'),
        key: 'enabled',
        render: (_, row: AiModelView) =>
          platformAdmin ? (
            <Switch
              aria-label={`${t('ai.models.platformEnabled')}: ${row.displayName}`}
              checked={row.enabled}
              loading={busy === `model-enabled:${row.id}`}
              onChange={(checked) => void togglePlatformModel(row, checked)}
            />
          ) : (
            t(row.enabled ? 'ai.models.enabled' : 'ai.models.disabled')
          ),
      },
      {
        title: t('ai.models.tenantEnabled'),
        key: 'tenantEnabled',
        render: (_, row: AiModelView) =>
          canManageTenantModels ? (
            <Switch
              aria-label={`${t('ai.models.tenantEnabled')}: ${row.displayName}`}
              checked={row.tenantEnabled}
              loading={busy === `preference:${row.id}`}
              onChange={(checked) => void changePreference(row, { enabled: checked })}
            />
          ) : (
            t(row.tenantEnabled ? 'ai.models.enabled' : 'ai.models.disabled')
          ),
      },
      {
        title: t('ai.models.default'),
        key: 'isDefault',
        render: (_, row: AiModelView) =>
          canManageTenantModels ? (
            <Button
              size="small"
              disabled={row.isDefault || busy === `preference:${row.id}`}
              onClick={() => void changePreference(row, { isDefault: true })}
            >
              {row.isDefault ? t('ai.models.default') : t('ai.models.setDefault')}
            </Button>
          ) : row.isDefault ? (
            t('ai.models.default')
          ) : (
            '—'
          ),
      },
      ...(platformAdmin
        ? [
            {
              title: t('common.actions'),
              key: 'actions',
              render: (_: unknown, row: AiModelView) => {
                const index = providerModels.findIndex((item) => item.id === row.id);
                return (
                  <Space size={2}>
                    <Button
                      type="text"
                      size="small"
                      aria-label={`${t('ai.models.moveModelUp')}: ${row.displayName}`}
                      icon={<ArrowUpOutlined />}
                      disabled={index <= 0 || busy !== null}
                      onClick={() => void moveModel(row, -1)}
                    />
                    <Button
                      type="text"
                      size="small"
                      aria-label={`${t('ai.models.moveModelDown')}: ${row.displayName}`}
                      icon={<ArrowDownOutlined />}
                      disabled={index < 0 || index >= providerModels.length - 1 || busy !== null}
                      onClick={() => void moveModel(row, 1)}
                    />
                    <Button
                      type="text"
                      size="small"
                      aria-label={`${t('ai.models.editModel')}: ${row.displayName}`}
                      icon={<EditOutlined />}
                      onClick={() => openModel(row)}
                    />
                    <Popconfirm
                      title={t('ai.models.deleteModelTitle', { name: row.displayName })}
                      description={t('ai.models.deleteModelBody')}
                      okText={t('ai.models.deleteOk')}
                      cancelText={t('common.rethink')}
                      onConfirm={() =>
                        runWrite(`model-delete:${row.id}`, () => deleteAiModel(row.id)).then(
                          (ok) => {
                            if (ok) {
                              setNotice(t('ai.models.deleted'));
                            }
                          },
                        )
                      }
                    >
                      <Button
                        type="text"
                        size="small"
                        danger
                        aria-label={`${t('ai.models.deleteModel')}: ${row.displayName}`}
                        icon={<DeleteOutlined />}
                      />
                    </Popconfirm>
                  </Space>
                );
              },
            },
          ]
        : []),
    ],
    [
      t,
      platformAdmin,
      busy,
      togglePlatformModel,
      canManageTenantModels,
      changePreference,
      providerModels,
      moveModel,
      openModel,
      runWrite,
      setNotice,
    ],
  );
}
