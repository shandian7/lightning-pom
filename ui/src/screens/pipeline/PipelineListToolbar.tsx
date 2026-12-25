// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Input, Space } from 'antd';
import { t } from '../../i18n/i18n';
import { Can, type PermissionState } from '../../permissions/PermissionProvider';

/** Toolbar for the pipeline list: primary create, secondary links, filter and refresh. */
export function PipelineListToolbar(props: {
  permissions: PermissionState;
  loading: boolean;
  nameDraft: string;
  onNameDraftChange: (value: string) => void;
  onNameChange: (name: string) => void;
  onCreate: () => void;
  onOpenTemplates: () => void;
  onOpenGrants: () => void;
  onOpenAdmission: () => void;
  onRefresh: () => void;
}) {
  const {
    permissions,
    loading,
    nameDraft,
    onNameDraftChange,
    onNameChange,
    onCreate,
    onOpenTemplates,
    onOpenGrants,
    onOpenAdmission,
    onRefresh,
  } = props;
  return (
    <div className="lp-toolbar">
      <Space wrap>
        {/* The page head already names the screen; this group keeps the primary action on the
                left so the toolbar reads as "do, then browse" rather than repeating the title. */}
        <Can action="MANAGE_PIPELINES">
          <Button type="primary" icon={<PlusOutlined />} onClick={() => onCreate()}>
            {t('pipelines.create')}
          </Button>
        </Can>
      </Space>
      <Space wrap>
        <Can action="READ_PIPELINE_DETAILS">
          <Button onClick={onOpenTemplates}>{t('pipelines.templates.title')}</Button>
        </Can>
        <Can action="MANAGE_PIPELINE_GRANTS">
          <Button onClick={onOpenGrants}>{t('pipelines.grants.title')}</Button>
        </Can>
        {permissions.permissions?.platformAdmin === true ||
        permissions.can('MANAGE_PIPELINE_QUOTA') ? (
          <Button onClick={onOpenAdmission}>{t('pipelines.admission.title')}</Button>
        ) : null}
        <Input.Search
          allowClear
          placeholder={t('common.name')}
          value={nameDraft}
          onChange={(event) => onNameDraftChange(event.target.value)}
          onSearch={() => onNameChange(nameDraft)}
        />
        <Button
          icon={<ReloadOutlined />}
          aria-label={t('common.refresh')}
          loading={loading}
          onClick={onRefresh}
        />
      </Space>
    </div>
  );
}
