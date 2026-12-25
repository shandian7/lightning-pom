// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Empty, Modal, Space, Switch, Typography } from 'antd';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import type { TableProps } from 'antd';
import type { BuildConfigView, BuildRepositoryView, Page } from '../../api/api';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';

/**
 * The screen's two table sections. They render whatever page and columns the screen hands them; the
 * create buttons and pagers write straight back into the screen's state.
 */
export function RepositorySection(props: {
  page: Page<BuildRepositoryView> | null;
  columns: TableProps<BuildRepositoryView>['columns'];
  onCreate: () => void;
  onPage: (current: number, size: number) => void;
}) {
  const repositories = props.page?.records ?? null;
  return (
    <>
      <h3 className="lp-section-title">{t('builds.repositories.title')}</h3>
      <Typography.Paragraph type="secondary">
        {t('builds.repositories.explainer')}
      </Typography.Paragraph>
      <Space style={{ marginBottom: 'var(--lp-space-3)' }}>
        {/* Recording a repository credential is owner-only on the control plane; hiding the door keeps an
            operator from a button that can only answer 403. */}
        <Can action="MANAGE_BUILD_REPOSITORY">
          <Button size="small" onClick={props.onCreate}>
            {t('builds.repositories.create')}
          </Button>
        </Can>
      </Space>
      <ReadableTable
        tableId="builds-repositories"
        rowKey="id"
        size="small"
        pagination={false}
        tableLayout="fixed"
        scroll={{ x: 840 }}
        columns={props.columns}
        reading={repositories}
        unreadText={
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={t('builds.repositories.unread')}
          />
        }
        emptyText={
          <Empty
            image={Empty.PRESENTED_IMAGE_SIMPLE}
            description={t('builds.repositories.empty')}
          />
        }
        toolbarExtra={<PageBar page={props.page} onChange={props.onPage} marginTop={0} />}
      />
    </>
  );
}

export function ConfigSection(props: {
  page: Page<BuildConfigView> | null;
  columns: TableProps<BuildConfigView>['columns'];
  hasRepositories: boolean;
  onCreate: () => void;
  onPage: (current: number, size: number) => void;
}) {
  const configs = props.page?.records ?? null;
  return (
    <>
      <h3 className="lp-section-title" style={{ marginTop: 'var(--lp-space-6)' }}>
        {t('builds.configs.title')}
      </h3>
      <Typography.Paragraph type="secondary">{t('builds.configs.explainer')}</Typography.Paragraph>
      <Space style={{ marginBottom: 'var(--lp-space-3)' }}>
        <Can button="builds.create">
          <Button
            size="small"
            type="primary"
            disabled={!props.hasRepositories}
            onClick={props.onCreate}
          >
            {t('builds.configs.create')}
          </Button>
        </Can>
        {props.hasRepositories ? null : (
          <Typography.Text type="secondary">{t('builds.configs.noRepository')}</Typography.Text>
        )}
      </Space>
      <ReadableTable
        tableId="builds-configs"
        rowKey="id"
        size="small"
        pagination={false}
        tableLayout="fixed"
        scroll={{ x: 1280 }}
        columns={props.columns}
        reading={configs}
        unreadText={
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('builds.configs.unread')} />
        }
        emptyText={
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('builds.configs.empty')} />
        }
        toolbarExtra={<PageBar page={props.page} onChange={props.onPage} marginTop={0} />}
      />
    </>
  );
}

/** The run confirmation: the DOCKER kind adds the push-image switch, nothing else to decide. */
export function RunModal(props: {
  target: BuildConfigView | null;
  starting: boolean;
  push: boolean;
  onPushChange: (push: boolean) => void;
  onStart: () => void;
  onClose: () => void;
}) {
  return (
    <Modal
      title={t('builds.runs.startTitle', { name: props.target?.name ?? '' })}
      open={props.target !== null}
      onCancel={props.onClose}
      onOk={props.onStart}
      okText={t('builds.configs.run')}
      cancelText={t('common.cancel')}
      confirmLoading={props.starting}
    >
      <Space orientation="vertical" size={8} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('builds.runs.startExplainer')}</Typography.Text>
        {props.target?.type === 'DOCKER' ? (
          <Space>
            <Switch checked={props.push} onChange={props.onPushChange} />
            <Typography.Text>{t('builds.configs.pushImage')}</Typography.Text>
          </Space>
        ) : null}
      </Space>
    </Modal>
  );
}
