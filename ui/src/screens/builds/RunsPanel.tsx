// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Flex, Popconfirm, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import {
  DEFAULT_PAGE_SIZE,
  cancelBuildRun,
  isFailure,
  listBuildRuns,
  type BuildConfigView,
  type BuildRunSummary,
  type Page,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { when } from '../../utils/time';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t, type MessageKey } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { RUN_STATUS_COLOR, isRunInFlight } from './constants';
import { RunLogDrawer } from './RunLogDrawer';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * One configuration's run history, as the config page's 运行历史 tab. A running run is polled; a settled
 * history is not asked again. Starting a run from the header opens this tab with that run's transcript
 * already open, so the operator sees the log rather than a row they have to find.
 */
export function RunsPanel(props: { config: BuildConfigView; autoOpenRunId?: string | null }) {
  const onHistoryFailure = useReport('build-history');
  const onCancelFailure = useReport('build-cancel');

  const [readFailure, setReadFailure] = useReadFailure();
  const [runPage, setRunPage] = useState<Page<BuildRunSummary> | null>(null);
  const runs = runPage?.records ?? null;
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [cancelling, setCancelling] = useState<string | null>(null);
  const [openRun, setOpenRun] = useState<string | null>(props.autoOpenRunId ?? null);

  // A start from the page header hands this tab the new run id after the tab is already mounted, so the
  // id has to be synced rather than read once as initial state.
  useEffect(() => {
    if (props.autoOpenRunId !== null && props.autoOpenRunId !== undefined) {
      setOpenRun(props.autoOpenRunId);
    }
  }, [props.autoOpenRunId]);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listBuildRuns(props.config.id, pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onHistoryFailure(escalatedFailure([answer]));
    } else {
      setReadFailure(null);
      setRunPage(answer);
      onHistoryFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [onHistoryFailure, props.config.id, pageNo, pageSize, setReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: `${props.config.id}:${pageNo}:${pageSize}`,
    active: runs?.some((run) => isRunInFlight(run.status)) === true,
  });

  const onCancel = useCallback(
    async (run: BuildRunSummary) => {
      setCancelling(run.id);
      const answer = await cancelBuildRun(props.config.id, run.id);
      setCancelling(null);
      if (isFailure(answer)) {
        onCancelFailure(answer);
        return;
      }
      onCancelFailure(null);
      void refresh();
    },
    [onCancelFailure, props.config.id, refresh],
  );

  const columns: TableProps<BuildRunSummary>['columns'] = useMemo(
    () => [
      { title: t('builds.runs.buildNo'), dataIndex: 'buildNo', key: 'buildNo', width: 80 },
      {
        title: t('builds.runs.status'),
        dataIndex: 'status',
        key: 'status',
        width: 130,
        render: (status: BuildRunSummary['status']) => (
          <Tag color={RUN_STATUS_COLOR[status]}>
            {t(`builds.runStatus.${status}` as MessageKey)}
          </Tag>
        ),
      },
      {
        title: t('builds.runs.commit'),
        dataIndex: 'commitSha',
        key: 'commitSha',
        width: 130,
        render: (sha: string | null) =>
          sha === null ? '—' : <Typography.Text code>{sha.slice(0, 10)}</Typography.Text>,
      },
      {
        title: t('builds.runs.revision'),
        dataIndex: 'sourceRevision',
        key: 'sourceRevision',
        width: 110,
        render: (revision: string | null) =>
          revision === null ? '—' : <Typography.Text code>{revision}</Typography.Text>,
      },
      {
        title: t('builds.runs.requestedAt'),
        dataIndex: 'requestedAtEpochMillis',
        key: 'requestedAtEpochMillis',
        width: 170,
        render: (millis: number) => when(millis),
      },
      {
        title: t('builds.runs.failure'),
        dataIndex: 'failureReason',
        key: 'failureReason',
        render: (reason: string | null) => reason ?? '—',
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 200,
        render: (_: unknown, run: BuildRunSummary) => (
          <Space size={4}>
            <Button size="small" onClick={() => setOpenRun(run.id)}>
              {t('builds.runs.logs')}
            </Button>
            {isRunInFlight(run.status) ? (
              <Can button="builds.cancel">
                <Popconfirm
                  title={t('builds.runs.cancelConfirm')}
                  description={t('builds.runs.cancelConfirmBody')}
                  okText={t('builds.runs.cancelConfirmOk')}
                  cancelText={t('common.rethink')}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => void onCancel(run)}
                >
                  <Button size="small" danger loading={cancelling === run.id}>
                    {t('builds.runs.cancel')}
                  </Button>
                </Popconfirm>
              </Can>
            ) : null}
          </Space>
        ),
      },
    ],
    [t, RUN_STATUS_COLOR, isRunInFlight, when, setOpenRun, onCancel, cancelling],
  );

  return (
    <>
      <Card
        title={t('builds.runs.title', { name: props.config.name })}
        extra={
          <Space size={8}>
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void refresh()}
            >
              {t('common.refresh')}
            </Button>
          </Space>
        }
      >
        <Flex vertical gap={12}>
          <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
          <ReadableTable
            tableId="build-runs"
            rowKey="id"
            size="small"
            pagination={false}
            tableLayout="fixed"
            scroll={{ x: 890 }}
            columns={columns}
            loading={loading && runs === null}
            reading={runs}
            unreadText={t('builds.runs.unread')}
            emptyText={t('builds.runs.empty')}
            toolbarExtra={
              <PageBar
                page={runPage}
                marginTop={0}
                onChange={(current, size) => {
                  setPageNo(current);
                  setPageSize(size);
                }}
              />
            }
          />
        </Flex>
      </Card>
      {openRun !== null ? (
        <RunLogDrawer
          config={props.config}
          runId={openRun}
          onClose={() => setOpenRun(null)}
          onChanged={() => void refresh()}
        />
      ) : null}
    </>
  );
}
