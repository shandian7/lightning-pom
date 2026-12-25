// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  ArrowLeftOutlined,
  DownloadOutlined,
  EditOutlined,
  EllipsisOutlined,
  PlayCircleOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { Button, Dropdown, Space } from 'antd';
import type { RefObject } from 'react';
import { t } from '../../i18n/i18n';
import { Can, type PermissionState } from '../../permissions/PermissionProvider';

/** Header of a pipeline definition detail page: title, import/export menu and the primary run actions. */
export function PipelineDefinitionHeader(props: {
  permissions: PermissionState;
  title: string;
  titleRef: RefObject<HTMLHeadingElement | null>;
  definitionId: string;
  busy: boolean;
  onBack: () => void;
  onImportFile: (file: File | undefined) => void;
  onExport: (format: 'json' | 'yaml') => void;
  onSaveTemplate: () => void;
  onEdit: () => void;
  onRun: () => void;
  onDryRun: () => void;
}) {
  const {
    permissions,
    title,
    titleRef,
    definitionId,
    busy,
    onBack,
    onImportFile,
    onExport,
    onSaveTemplate,
    onEdit,
    onRun,
    onDryRun,
  } = props;
  return (
    <Space wrap>
      <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={onBack}>
        {t('pipelines.title')}
      </Button>
      <h2 className="lp-detail-title" tabIndex={-1} ref={titleRef} aria-label={title}>
        {title}
      </h2>
      {/* The header keeps one primary action (run) and the routine edit. Export/import/template are
              occasional, so they live behind one named More menu instead of competing with run. */}
      <Dropdown
        menu={{
          items: [
            ...(permissions.can('MANAGE_PIPELINES')
              ? [
                  {
                    key: 'import',
                    icon: <UploadOutlined aria-hidden="true" />,
                    label: t('pipelines.import'),
                  },
                ]
              : []),
            {
              key: 'export-json',
              icon: <DownloadOutlined aria-hidden="true" />,
              label: t('pipelines.exportJson'),
            },
            {
              key: 'export-yaml',
              icon: <DownloadOutlined aria-hidden="true" />,
              label: t('pipelines.exportYaml'),
            },
            ...(permissions.can('MANAGE_PIPELINES')
              ? [
                  {
                    key: 'save-template',
                    label: t('pipelines.templates.save'),
                  },
                ]
              : []),
          ],
          onClick: ({ key }) => {
            if (key === 'import') {
              document.getElementById(`pipeline-import-${definitionId}`)?.click();
            } else if (key === 'export-json') {
              onExport('json');
            } else if (key === 'export-yaml') {
              onExport('yaml');
            } else if (key === 'save-template') {
              onSaveTemplate();
            }
          },
        }}
      >
        <Button icon={<EllipsisOutlined />} aria-label={t('common.more')} />
      </Dropdown>
      <Can action="MANAGE_PIPELINES">
        <input
          id={`pipeline-import-${definitionId}`}
          type="file"
          accept=".json,.yaml,.yml,application/json,application/yaml"
          hidden
          onChange={(event) => {
            onImportFile(event.target.files?.[0]);
            event.target.value = '';
          }}
        />
        <Button icon={<EditOutlined />} onClick={() => onEdit()}>
          {t('pipelines.edit')}
        </Button>
      </Can>
      <Can action="RUN_PIPELINES">
        <Button type="primary" icon={<PlayCircleOutlined />} loading={busy} onClick={() => onRun()}>
          {t('pipelines.run')}
        </Button>
        <Button loading={busy} onClick={() => onDryRun()}>
          {t('pipelines.dryRunAction')}
        </Button>
      </Can>
    </Space>
  );
}
