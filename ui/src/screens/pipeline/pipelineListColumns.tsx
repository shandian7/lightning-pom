// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  CopyOutlined,
  DeleteOutlined,
  EditOutlined,
  EllipsisOutlined,
  PlayCircleOutlined,
  RedoOutlined,
} from '@ant-design/icons';
import { Button, Dropdown, Popconfirm, Space, Switch, Tag } from 'antd';
import { useMemo, type ReactNode } from 'react';
import {
  getPipeline,
  isFailure,
  type PipelineDefinitionSummaryView,
  type PipelineDefinitionView,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can, type PermissionState } from '../../permissions/PermissionProvider';
import { PipelineStatusTag } from './PipelineStatusTag';
import { rememberReturnContext } from './navigation';

/** Columns for the pipeline definition list, including the row actions menu. */
export function usePipelineListColumns(args: {
  permissions: PermissionState;
  busy: string | null;
  toggle: (row: PipelineDefinitionSummaryView) => Promise<void>;
  run: (id: string) => Promise<void>;
  dryRun: (id: string) => Promise<void>;
  remove: (row: PipelineDefinitionSummaryView) => Promise<void>;
  onOpen: (id: string) => void;
  listPrefix: string;
  listContext: string;
  setEditor: (editor: PipelineDefinitionView | 'new' | null) => void;
  setCopying: (row: PipelineDefinitionSummaryView | null) => void;
  setCopyName: (name: string) => void;
}) {
  const {
    permissions,
    busy,
    toggle,
    run,
    dryRun,
    remove,
    onOpen,
    listPrefix,
    listContext,
    setEditor,
    setCopying,
    setCopyName,
  } = args;
  const columns = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name' },
      {
        title: t('common.status'),
        key: 'status',
        render: (_: unknown, row: PipelineDefinitionSummaryView) =>
          row.lastRunStatus ? <PipelineStatusTag status={row.lastRunStatus} /> : <Tag>—</Tag>,
      },
      {
        title: t('pipelines.enabled'),
        dataIndex: 'enabled',
        key: 'enabled',
        render: (_: unknown, row: PipelineDefinitionSummaryView) => (
          <Can action="MANAGE_PIPELINES">
            <Switch
              checked={row.enabled}
              disabled={busy === row.id}
              aria-label={t(row.enabled ? 'pipelines.disableNamed' : 'pipelines.enableNamed', {
                name: row.name,
              })}
              onChange={() => void toggle(row)}
            />
          </Can>
        ),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineDefinitionSummaryView) => {
          // The two actions an operator reaches for sit in the row; the occasional ones (dry run, edit,
          // copy) sit behind one menu. Delete stays out of that menu on purpose - a destructive step should
          // not hide behind the same affordance as a routine one.
          const moreItems: { key: string; icon: ReactNode; label: string; disabled?: boolean }[] =
            [];
          if (permissions.can('RUN_PIPELINES')) {
            moreItems.push({
              key: 'dry-run',
              // The icon is decoration: without aria-hidden its own aria-label ("redo") would be read
              // out before the item's label.
              icon: <RedoOutlined aria-hidden="true" />,
              label: t('pipelines.dryRunAction'),
              disabled: !row.enabled || busy === row.id,
            });
          }
          if (permissions.can('MANAGE_PIPELINES')) {
            moreItems.push({
              key: 'edit',
              icon: <EditOutlined aria-hidden="true" />,
              label: t('pipelines.edit'),
            });
            moreItems.push({
              key: 'copy',
              icon: <CopyOutlined aria-hidden="true" />,
              label: t('pipelines.copy'),
            });
          }
          return (
            <Space wrap>
              <Can action="READ_PIPELINE_DETAILS">
                <Button
                  data-pipeline-return={row.id}
                  onClick={() => {
                    rememberReturnContext(listPrefix || listContext, row.id);
                    onOpen(row.id);
                  }}
                >
                  {t('common.detail')}
                </Button>
              </Can>
              <Can action="RUN_PIPELINES">
                <Button
                  type="primary"
                  icon={<PlayCircleOutlined />}
                  loading={busy === row.id}
                  disabled={!row.enabled}
                  onClick={() => void run(row.id)}
                >
                  {t('pipelines.run')}
                </Button>
              </Can>
              {moreItems.length > 0 ? (
                <Dropdown
                  trigger={['hover', 'click']}
                  menu={{
                    items: moreItems,
                    onClick: ({ key }) => {
                      if (key === 'dry-run') {
                        void dryRun(row.id);
                      } else if (key === 'edit') {
                        void getPipeline(row.id).then((answer) => {
                          if (!isFailure(answer)) setEditor(answer);
                        });
                      } else if (key === 'copy') {
                        setCopying(row);
                        setCopyName(`${row.name}-copy`);
                      }
                    },
                  }}
                >
                  <Button icon={<EllipsisOutlined />} aria-label={t('common.more')} />
                </Dropdown>
              ) : null}
              <Can action="MANAGE_PIPELINES">
                <Popconfirm
                  title={t('pipelines.deleteNamedConfirm', { name: row.name })}
                  onConfirm={() => void remove(row)}
                >
                  <Button
                    danger
                    icon={<DeleteOutlined />}
                    aria-label={t('pipelines.delete')}
                    loading={busy === row.id}
                  />
                </Popconfirm>
              </Can>
            </Space>
          );
        },
      },
    ],
    [
      t,
      permissions,
      busy,
      toggle,
      run,
      dryRun,
      remove,
      onOpen,
      listPrefix,
      listContext,
      setEditor,
      setCopying,
      setCopyName,
    ],
  );

  return columns;
}
