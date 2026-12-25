// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined, StopOutlined } from '@ant-design/icons';
import { Alert, Button, Drawer, Empty, Popconfirm, Space, Tag, Typography } from 'antd';
import { DEFAULT_PAGE_SIZE, type Agent } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { LocalWriteFailure } from '../../components/LocalWriteFailure';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { BatchDispatchForm } from './BatchDispatchForm';
import { batchHistoryColumns, batchTargetColumns } from './batchColumns';
import { useCommandBatch } from './useCommandBatch';

/**
 * The batch fan-out's operator surface: pick the machines in the list, pick one script template, set the
 * recorded concurrency and the timeout, and read the batch as per-target states. The drawer owns two
 * readings - the batch just dispatched (polled while it runs) and the history list - and never pretends a
 * cancelled batch stopped the commands that were already running.
 */

export { buildBatchDispatch } from './batchModel';

export function BatchDrawer(props: {
  open: boolean;
  agents: Agent[];
  /** Drops one machine from the parent's selection; without it the list is read-only. */
  onRemoveAgent?: (agentId: string) => void;
  onClose: () => void;
}) {
  const batch = useCommandBatch(props.open, props.agents, props.onClose);

  return (
    <Drawer
      open={props.open}
      onClose={batch.requestClose}
      size={720}
      title={t('batch.title', { count: props.agents.length })}
    >
      <LocalWriteFailure failure={batch.writeFailure.failure} onClose={batch.writeFailure.clear} />
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        {batch.notice !== null ? (
          <Alert
            type="info"
            showIcon
            closable
            title={batch.notice}
            onClose={() => batch.setNotice(null)}
          />
        ) : null}

        {/* Who receives the script is the one thing this form used to leave out: the title carried a count
            and nothing named the machines, so a stale selection could not be noticed before submitting. */}
        <Alert
          type="info"
          showIcon
          title={t('batch.targetsTitle', { count: props.agents.length })}
          description={
            <Space orientation="vertical" size={4}>
              <Space size={[4, 4]} wrap>
                {props.agents.map((agent) => (
                  <Tag
                    key={agent.id}
                    closable={props.onRemoveAgent !== undefined}
                    onClose={(event) => {
                      event.preventDefault();
                      props.onRemoveAgent?.(agent.id);
                    }}
                  >
                    {agent.name}
                  </Tag>
                ))}
              </Space>
              {props.onRemoveAgent === undefined ? null : (
                <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                  {t('batch.targetsHint')}
                </Typography.Text>
              )}
            </Space>
          }
        />

        <BatchDispatchForm
          form={batch.form}
          scripts={batch.scripts}
          dispatching={batch.dispatching}
          onDispatch={batch.onDispatch}
        />

        {batch.batch !== null ? (
          <ReadableTable
            tableUi={false}
            rowKey="agentId"
            size="small"
            pagination={false}
            columns={batchTargetColumns(props.agents)}
            reading={batch.batch.targets}
            emptyText={
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('batch.targetsEmpty')} />
            }
            scroll={{ x: 620 }}
            title={() => (
              <Space size={8}>
                <Tag>{batch.batch?.status}</Tag>
                <Typography.Text type="secondary">
                  {batch.batch?.cancelRequested
                    ? t('batch.cancelRequestedYes')
                    : t('batch.cancelRequestedNo')}
                </Typography.Text>
                {batch.batch?.status === 'RUNNING' && !batch.batch?.cancelRequested ? (
                  <Can button="agents.dispatch">
                    <Popconfirm
                      title={t('batch.cancelConfirm')}
                      description={t('batch.cancelConfirmBody')}
                      okText={t('batch.cancel')}
                      cancelText={t('common.rethink')}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => void batch.onCancel()}
                    >
                      <Button
                        size="small"
                        danger
                        icon={<StopOutlined />}
                        loading={batch.cancelling}
                      >
                        {t('batch.cancel')}
                      </Button>
                    </Popconfirm>
                  </Can>
                ) : null}
              </Space>
            )}
          />
        ) : null}

        <ReadableTable
          tableUi={false}
          rowKey="id"
          size="small"
          pagination={false}
          columns={batchHistoryColumns((id) => void batch.openBatch(id))}
          reading={batch.history?.records ?? null}
          scroll={{ x: 560 }}
          title={() => (
            <Space size={8}>
              {t('batch.history')}
              <Button
                size="small"
                icon={<ReloadOutlined />}
                onClick={() =>
                  void batch.reloadHistory(
                    batch.history?.current ?? 1,
                    batch.history?.size ?? DEFAULT_PAGE_SIZE,
                  )
                }
              >
                {t('common.refresh')}
              </Button>
            </Space>
          )}
          emptyText={
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('batch.historyEmpty')} />
          }
        />
        <PageBar
          page={batch.history}
          marginTop={0}
          onChange={(current, size) => void batch.reloadHistory(current, size)}
        />
      </Space>
    </Drawer>
  );
}
