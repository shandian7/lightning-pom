// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  ArrowLeftOutlined,
  DeleteOutlined,
  PlusOutlined,
  ReloadOutlined,
  ShareAltOutlined,
} from '@ant-design/icons';
import { Alert, Button, Card, Empty, Input, Pagination, Popconfirm, Space, Tag } from 'antd';
import { useMemo } from 'react';
import type { PipelineTemplateSummaryView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { PipelineTemplateEditorDialog } from './PipelineTemplateStages';
import { PipelineTemplateShares, ShareTemplateModal } from './PipelineTemplateShares';
import { PipelineTemplateInstantiateModal } from './PipelineTemplateInstantiateModal';
import { PipelineTemplatePortableModal } from './PipelineTemplatePortableModal';
import { usePipelineTemplates } from './usePipelineTemplates';

export function PipelineTemplates(props: {
  onBack: () => void;
  onOpenDefinition: (id: string) => void;
}) {
  const panel = usePipelineTemplates(props.onOpenDefinition);
  const {
    busy,
    openTemplate,
    openInstantiate,
    setSharing,
    remove,
    refresh,
    loading,
    page,
    current,
    size,
    name,
    setCurrent,
    setSize,
    setName,
    lastReadAt,
    stale,
    readFailures,
    retryAll,
  } = panel;

  const columns = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name' },
      { title: t('common.version'), dataIndex: 'templateVersion', key: 'templateVersion' },
      { title: t('pipelines.description'), dataIndex: 'description', key: 'description' },
      {
        title: t('pipelines.templates.origin'),
        key: 'origin',
        render: (_: unknown, row: PipelineTemplateSummaryView) =>
          row.shared ? <Tag color="blue">{t('pipelines.templates.shared')}</Tag> : '—',
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineTemplateSummaryView) => (
          <Space wrap>
            <Can action="READ_PIPELINE_DETAILS">
              <Button onClick={() => void openTemplate(row)}>{t('common.detail')}</Button>
            </Can>
            <Can action="MANAGE_PIPELINE_TEMPLATES">
              <Button
                type="primary"
                loading={busy === row.id}
                onClick={() => void openInstantiate(row)}
              >
                {t('pipelines.templates.instantiate')}
              </Button>
              {!row.shared ? (
                <>
                  <Button
                    icon={<ShareAltOutlined />}
                    aria-label={t('pipelines.shares.share')}
                    onClick={() => setSharing(row)}
                  />
                  <Popconfirm
                    title={t('pipelines.deleteNamedConfirm', { name: row.name })}
                    onConfirm={() => void remove(row.id)}
                  >
                    <Button
                      danger
                      icon={<DeleteOutlined />}
                      aria-label={t('pipelines.delete')}
                      loading={busy === row.id}
                    />
                  </Popconfirm>
                </>
              ) : null}
            </Can>
          </Space>
        ),
      },
    ],
    [t, busy, openTemplate, openInstantiate, setSharing, remove],
  );

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailures.list, readFailures.template]} onRetry={retryAll} />
        <Space wrap>
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
          <h2 className="lp-detail-title">{t('pipelines.templates.title')}</h2>
          <Can action="MANAGE_PIPELINE_TEMPLATES">
            <Button type="primary" icon={<PlusOutlined />} onClick={() => panel.setEditor('new')}>
              {t('pipelines.templates.create')}
            </Button>
          </Can>
          <Input.Search
            allowClear
            placeholder={t('common.name')}
            value={name}
            onChange={(event) => setName(event.target.value)}
            onSearch={() => void refresh()}
          />
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        </Space>
        <ReadableTable
          tableId="pipelines-templates"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.templates.unread')} />}
          emptyText={<Empty description={t('pipelines.templates.empty')} />}
          columns={columns}
          pagination={false}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(next, nextSize) => {
                setCurrent(next);
                setSize(nextSize);
              }}
            />
          }
        />
        <Space>
          <span>{lastReadAt?.toLocaleString() ?? ''}</span>
          {stale ? (
            <Alert
              type="warning"
              title={t('common.readStale', { at: lastReadAt?.toLocaleString() ?? '' })}
            />
          ) : null}
        </Space>
      </Space>
      {panel.editor ? (
        <PipelineTemplateEditorDialog
          initial={panel.editor === 'new' ? null : panel.editor}
          references={{
            builds: panel.bindingCatalog.builds,
            scripts: panel.bindingCatalog.scripts,
            agents: panel.bindingCatalog.agents,
            channels: panel.bindingCatalog.channels,
            members: panel.bindingCatalog.members,
            membersFailed: panel.bindingCatalog.membersFailed,
            pipelines: panel.bindingCatalog.pipelines,
            assets: panel.bindingCatalog.assets,
          }}
          onCancel={() => panel.setEditor(null)}
          onSaved={() => {
            panel.setEditor(null);
            void refresh();
          }}
        />
      ) : null}
      <PipelineTemplateShares />
      {panel.sharing ? (
        <ShareTemplateModal
          template={panel.sharing}
          onClose={() => panel.setSharing(null)}
          onDone={() => {
            panel.setSharing(null);
            void refresh();
          }}
        />
      ) : null}
      <PipelineTemplateInstantiateModal panel={panel} />
      <PipelineTemplatePortableModal
        portable={panel.portable}
        onClose={() => panel.setPortable(null)}
      />
    </Card>
  );
}
