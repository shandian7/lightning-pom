// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlayCircleOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Empty, Space, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { releaseColumns, targetColumns } from './releaseColumns';
import type { ReleasePanelModel } from './useReleasePanel';

export function ReleaseBatchesTable(props: { panel: ReleasePanelModel }) {
  const panel = props.panel;
  const columns = releaseColumns({
    busy: panel.busy,
    buildNoOf: panel.buildNoOf,
    openSteps: panel.openSteps,
    onRollback: panel.setRollbackFor,
    onForm: panel.setFormFor,
    prefill: panel.prefill,
    previousSuccess: panel.previousSuccess,
    submit: panel.submit,
    stop: panel.stop,
  });
  const targets = targetColumns(panel.agentName);

  return (
    <Card
      title={t('builds.release.historyTitle')}
      extra={
        <Space size={8}>
          <ReadStamp lastReadAt={panel.lastReadAt} stale={panel.stale} />
          <Can button="builds.run">
            <Button
              size="small"
              type="primary"
              icon={<PlayCircleOutlined />}
              disabled={panel.releasable.length === 0}
              onClick={() => panel.setPickerOpen(true)}
            >
              {t('builds.release.start')}
            </Button>
          </Can>
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={panel.loading}
            onClick={() => void panel.refresh()}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        {panel.notice === null ? null : (
          <Alert
            type="success"
            showIcon
            closable
            title={panel.notice}
            onClose={() => panel.setNotice(null)}
          />
        )}
        <InlineFailures
          failures={[
            panel.readFailures.batch,
            panel.readFailures.runs,
            panel.readFailures.agents,
            panel.readFailures.history,
          ]}
          onRetry={panel.retryReads}
        />
        <Typography.Text type="secondary">{t('builds.history.explainer')}</Typography.Text>
        <ReadableTable
          tableId="builds-release-batches"
          rowKey="id"
          size="small"
          pagination={false}
          tableLayout="fixed"
          scroll={{ x: 1160 }}
          columns={columns}
          reading={panel.batches}
          unreadText={
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('builds.history.unread')} />
          }
          emptyText={
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('builds.history.empty')} />
          }
          toolbarExtra={<PageBar page={panel.batchPage} marginTop={0} onChange={panel.setPage} />}
          expandable={{
            expandedRowRender: (batch) => (
              <ReadableTable
                tableUi={false}
                rowKey="id"
                size="small"
                pagination={false}
                columns={targets}
                reading={batch.targets}
                emptyText={
                  <Empty
                    image={Empty.PRESENTED_IMAGE_SIMPLE}
                    description={t('builds.release.targetsEmpty')}
                  />
                }
                scroll={{ x: 560 }}
              />
            ),
          }}
        />
      </Space>
    </Card>
  );
}
