import { PlayCircleOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Empty, Modal, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  cancelBuildRelease,
  DEFAULT_PAGE_SIZE,
  isFailure,
  listAgents,
  listBuildRuns,
  listConfigBuildReleases,
  startBuildRelease,
  type Agent,
  type BuildConfigView,
  type BuildReleaseTargetView,
  type BuildReleaseView,
  type BuildReleaseWrite,
  type BuildRunSummary,
  type Failure,
  type Page,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { when } from '../../utils/time';
import { PageBar } from '../../components/PageBar';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { RELEASE_STATUS_COLOR } from './constants';
import { ReleaseModal, type ReleasePrefill, type ReleaseRun } from './ReleaseModal';
import { ReleaseStepsDrawer } from './ReleaseStepsDrawer';
import { RollbackModal } from './RollbackModal';

type FormRequest = { run: ReleaseRun; initial?: ReleasePrefill };

/**
 * One configuration's release batches, as the config page's 发布 tab (M8-4).
 *
 * <p>The batch and its targets, "copy this release" (a prefilled form), "release again" (the same request,
 * confirmed), "retry the failed machines only" (a new batch over the failed subset) and "roll back to the
 * previous successful release" (a normal release of an older succeeded run, prefilled from the configuration
 * history). Rollback is deliberately not a file-level restore: the earlier run's artifacts are shipped again.
 *
 * <p>A new release starts from a run picker rather than a row: the artifacts belong to a succeeded run, so
 * the tab asks which one before it opens the form.
 */
export function ReleasePanel(props: {
  config: BuildConfigView;
  report: Reporter;
  autoOpenBatchId?: string | null;
}) {
  const onHistoryFailure = props.report('build-release-history');
  const onWriteFailure = props.report('build-release');
  const [readFailures, setReadFailures] = useState<{
    batch?: Failure;
    runs?: Failure;
    agents?: Failure;
    history?: Failure;
  }>({});
  const [batchPage, setBatchPage] = useState<Page<BuildReleaseView> | null>(null);
  const batches = batchPage?.records ?? null;
  // The rollback door looks for the newest earlier success anywhere in the configuration's history, not
  // just on the page being viewed - that batch may belong to a run that has left the recent window.
  const [history, setHistory] = useState<BuildReleaseView[] | null>(null);
  // Bumped when a write changes the history, so the picker's wider read is not repeated on every poll.
  const [historyEpoch, setHistoryEpoch] = useState(0);
  const [runs, setRuns] = useState<BuildRunSummary[]>([]);
  const [agents, setAgents] = useState<Agent[]>([]);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [stepsForId, setStepsForId] = useState<string | null>(null);
  const [stepsSnapshot, setStepsSnapshot] = useState<BuildReleaseView | null>(null);
  const [rollbackFor, setRollbackFor] = useState<BuildReleaseView | null>(null);
  const [formFor, setFormFor] = useState<FormRequest | null>(null);
  const [pickerOpen, setPickerOpen] = useState(false);
  const runsRef = useRef(new Set<string>());

  const openSteps = useCallback((batch: BuildReleaseView) => {
    setStepsForId(batch.id);
    setStepsSnapshot(batch);
  }, []);
  const closeSteps = useCallback(() => {
    setStepsForId(null);
    setStepsSnapshot(null);
  }, []);
  const applyRuns = useCallback((rows: BuildRunSummary[]) => {
    setRuns(rows);
    runsRef.current = new Set(rows.map((run) => run.id));
  }, []);

  useEffect(() => {
    if (props.autoOpenBatchId == null) {
      return;
    }
    const batch =
      batches?.find((candidate) => candidate.id === props.autoOpenBatchId) ??
      history?.find((candidate) => candidate.id === props.autoOpenBatchId);
    if (batch != null) {
      openSteps(batch);
    }
  }, [batches, history, props.autoOpenBatchId, openSteps]);

  const reloadFull = useCallback(async (): Promise<boolean> => {
    setLoading(true);
    const [batchAnswer, runsAnswer, agentAnswer] = await Promise.all([
      listConfigBuildReleases(props.config.id, pageNo, pageSize),
      listBuildRuns(props.config.id, 1, 200),
      listAgents(),
    ]);
    const failures: { batch?: Failure; runs?: Failure; agents?: Failure } = {};
    if (isFailure(batchAnswer)) {
      failures.batch = batchAnswer;
    } else {
      setBatchPage(batchAnswer);
    }
    if (isFailure(runsAnswer)) {
      failures.runs = runsAnswer;
    } else {
      applyRuns(runsAnswer.records);
    }
    if (isFailure(agentAnswer)) {
      failures.agents = agentAnswer;
    } else {
      setAgents(agentAnswer.records);
    }
    setReadFailures((current) => {
      const next = { ...current };
      for (const key of ['batch', 'runs', 'agents'] as const) {
        if (failures[key] === undefined) {
          delete next[key];
        } else {
          next[key] = failures[key];
        }
      }
      return next;
    });
    onHistoryFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [applyRuns, onHistoryFailure, props.config.id, pageNo, pageSize]);

  const pollBatch = useCallback(async (): Promise<boolean> => {
    const answer = await listConfigBuildReleases(props.config.id, pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailures((current) => ({ ...current, batch: answer }));
      onHistoryFailure(escalatedFailure([answer]));
      return false;
    }
    setBatchPage(answer);
    setReadFailures((current) => {
      if (current.batch === undefined) {
        return current;
      }
      const next = { ...current };
      delete next.batch;
      return next;
    });
    const hasNewRun = answer.records.some((batch) => !runsRef.current.has(batch.runId));
    if (hasNewRun) {
      const runsAnswer = await listBuildRuns(props.config.id, 1, 200);
      if (isFailure(runsAnswer)) {
        setReadFailures((current) => ({ ...current, runs: runsAnswer }));
        onHistoryFailure(escalatedFailure([runsAnswer]));
        return false;
      }
      applyRuns(runsAnswer.records);
      setReadFailures((current) => {
        if (current.runs === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.runs;
        return next;
      });
    }
    onHistoryFailure(null);
    return true;
  }, [applyRuns, onHistoryFailure, pageNo, pageSize, props.config.id]);

  // The rollback picker needs the whole history, not the page on screen. Reading it inside `reload` made
  // every poll of a running batch fire up to 21 serial requests; this runs on configuration or epoch
  // change instead. A refused page is reported and keeps the previous history - it never silently
  // narrows the picker to a truncated list.
  useEffect(() => {
    let alive = true;
    const load = async (): Promise<void> => {
      const first = await listConfigBuildReleases(props.config.id, 1, 200);
      if (!alive) {
        return;
      }
      if (isFailure(first)) {
        setReadFailures((current) => ({ ...current, history: first }));
        onHistoryFailure(escalatedFailure([first]));
        return;
      }
      let all = first.records;
      const pages = Math.min(first.pages, 20);
      const results: Awaited<ReturnType<typeof listConfigBuildReleases>>[] = [];
      results[1] = first;
      let nextPage = 2;
      const workers = Array.from({ length: Math.min(3, Math.max(0, pages - 1)) }, async () => {
        while (nextPage <= pages) {
          const current = nextPage;
          nextPage += 1;
          results[current] = await listConfigBuildReleases(props.config.id, current, 200);
        }
      });
      await Promise.all(workers);
      if (!alive) {
        return;
      }
      for (let current = 2; current <= pages; current += 1) {
        const next = results[current];
        if (!next || isFailure(next)) {
          if (next) {
            const failure = next;
            setReadFailures((current) => ({ ...current, history: failure }));
            onHistoryFailure(escalatedFailure([failure]));
          }
          return;
        }
        all = all.concat(next.records);
      }
      if (!alive) {
        return;
      }
      setHistory(all);
      setReadFailures((current) => {
        if (current.history === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.history;
        return next;
      });
      onHistoryFailure(null);
    };
    void load();
    return () => {
      alive = false;
    };
  }, [historyEpoch, onHistoryFailure, props.config.id]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reloadFull, {
    subject: `${props.config.id}:${pageNo}:${pageSize}`,
    active: batches?.some((batch) => batch.status === 'RUNNING') === true,
    pollRead: pollBatch,
  });

  // Both lookups run once per rendered cell for every batch, and this table polls while a release is in
  // flight. A Map built once per read turns those repeated O(n) scans into O(1) reads.
  const agentNames = useMemo(
    () => new Map(agents.map((agent) => [agent.id, agent.name])),
    [agents],
  );
  const buildNos = useMemo(() => new Map(runs.map((run) => [run.id, run.buildNo])), [runs]);

  const agentName = useCallback((id: string) => agentNames.get(id) ?? id, [agentNames]);

  const buildNoOf = useCallback(
    (runId: string): number | undefined => buildNos.get(runId),
    [buildNos],
  );

  const prefill = useCallback(
    (batch: BuildReleaseView, noticeText: string): ReleasePrefill => ({
      targets: batch.targets.map((target) => ({
        targetAgentId: target.agentId,
        rootId: target.rootId,
        path: target.targetPath,
        replaceExisting: target.replaceExisting,
      })),
      preScriptId: batch.preScriptId,
      postScriptId: batch.postScriptId,
      notice: noticeText,
    }),
    [],
  );

  const submit = useCallback(
    async (batch: BuildReleaseView, targets: BuildReleaseTargetView[]) => {
      if (targets.length === 0) {
        return;
      }
      const request: BuildReleaseWrite = {
        targets: targets.map((target) => ({
          targetAgentId: target.agentId,
          rootId: target.rootId,
          path: target.targetPath,
          replaceExisting: target.replaceExisting,
        })),
        preScriptId: batch.preScriptId ?? undefined,
        postScriptId: batch.postScriptId ?? undefined,
      };
      setBusy(batch.id);
      const answer = await startBuildRelease(props.config.id, batch.runId, request);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.history.submitted'));
      setHistoryEpoch((value) => value + 1);
      await refresh();
    },
    [onWriteFailure, props.config.id, refresh],
  );

  const stop = useCallback(
    async (batch: BuildReleaseView) => {
      setBusy(batch.id);
      const answer = await cancelBuildRelease(batch.id);
      setBusy(null);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      setNotice(t('builds.history.cancelled'));
      setHistoryEpoch((value) => value + 1);
      await refresh();
    },
    [onWriteFailure, refresh],
  );

  /** The newest successful batch older than the one the operator is looking at. */
  const previousSuccess = useCallback(
    (batch: BuildReleaseView): BuildReleaseView | null =>
      (history ?? []).find(
        (candidate) =>
          candidate.status === 'SUCCEEDED' &&
          candidate.id !== batch.id &&
          candidate.requestedAtEpochMillis < batch.requestedAtEpochMillis,
      ) ?? null,
    [history],
  );

  const targetColumns: TableProps<BuildReleaseTargetView>['columns'] = [
    {
      title: t('builds.release.target'),
      dataIndex: 'agentId',
      key: 'agentId',
      render: (id: string) => agentName(id),
    },
    {
      title: t('builds.release.root'),
      dataIndex: 'rootId',
      key: 'rootId',
      render: (rootId: string) => <IdentifierText id={rootId} copyable />,
    },
    { title: t('builds.release.path'), dataIndex: 'targetPath', key: 'targetPath' },
    {
      title: t('builds.release.status'),
      dataIndex: 'status',
      key: 'status',
      render: (status: BuildReleaseTargetView['status']) => (
        <EnumTag domain="releaseStatus" value={status} color={RELEASE_STATUS_COLOR[status]} />
      ),
    },
    {
      title: t('builds.release.failure'),
      dataIndex: 'failureReason',
      key: 'failureReason',
      render: (reason: string | null) => reason ?? '—',
    },
  ];

  const columns: TableProps<BuildReleaseView>['columns'] = useMemo(
    () => [
      {
        title: t('builds.history.requestedAt'),
        dataIndex: 'requestedAtEpochMillis',
        key: 'requestedAtEpochMillis',
        width: 170,
        render: (millis: number) => when(millis),
      },
      {
        title: t('builds.history.buildNo'),
        key: 'buildNo',
        width: 100,
        render: (_: unknown, batch: BuildReleaseView) => buildNoOf(batch.runId) ?? '—',
      },
      {
        title: t('builds.release.status'),
        dataIndex: 'status',
        key: 'status',
        width: 110,
        render: (status: BuildReleaseView['status']) => (
          <EnumTag domain="releaseStatus" value={status} />
        ),
      },
      {
        title: t('builds.history.counts'),
        key: 'counts',
        width: 170,
        render: (_: unknown, batch: BuildReleaseView) =>
          t('builds.release.counts', {
            succeeded: batch.succeededCount,
            failed: batch.failedCount,
          }),
      },
      {
        title: t('builds.release.failure'),
        dataIndex: 'failureReason',
        key: 'failureReason',
        width: 150,
        render: (reason: string | null) => reason ?? '—',
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 420,
        render: (_: unknown, batch: BuildReleaseView) => {
          const failed = batch.targets.filter((target) => target.status === 'FAILED');
          const previous = previousSuccess(batch);
          return (
            <Space size={4} wrap>
              <Button size="small" onClick={() => openSteps(batch)}>
                {t('builds.history.logs')}
              </Button>
              {batch.status !== 'RUNNING' ? (
                <Can button="builds.rollback">
                  <Button size="small" danger onClick={() => setRollbackFor(batch)}>
                    {t('builds.history.undo')}
                  </Button>
                </Can>
              ) : null}
              {batch.status === 'RUNNING' ? (
                <Popconfirm
                  title={t('builds.history.cancelConfirm')}
                  okText={t('builds.history.cancelConfirmOk')}
                  cancelText={t('common.rethink')}
                  onConfirm={() => void stop(batch)}
                >
                  <Button size="small" danger loading={busy === batch.id}>
                    {t('builds.history.cancel')}
                  </Button>
                </Popconfirm>
              ) : null}
              {/* A running batch is still writing to its targets; copying it, releasing it again or retrying
                its failed machines would race the run in flight, so those doors close while it runs. */}
              <Button
                size="small"
                disabled={batch.status === 'RUNNING'}
                onClick={() =>
                  setFormFor({
                    run: { id: batch.runId, buildNo: buildNoOf(batch.runId) },
                    initial: prefill(batch, t('builds.history.copyNotice')),
                  })
                }
              >
                {t('builds.history.copy')}
              </Button>
              <Popconfirm
                title={t('builds.history.againConfirm', { count: batch.targets.length })}
                okText={t('builds.history.againConfirmOk')}
                cancelText={t('common.rethink')}
                onConfirm={() => void submit(batch, batch.targets)}
              >
                <Button
                  size="small"
                  loading={busy === batch.id}
                  disabled={batch.status === 'RUNNING'}
                >
                  {t('builds.history.again')}
                </Button>
              </Popconfirm>
              {failed.length === 0 ? null : (
                <Popconfirm
                  title={t('builds.history.retryConfirm', { count: failed.length })}
                  okText={t('builds.history.retryConfirmOk')}
                  cancelText={t('common.rethink')}
                  onConfirm={() => void submit(batch, failed)}
                >
                  <Button
                    size="small"
                    loading={busy === batch.id}
                    disabled={batch.status === 'RUNNING'}
                  >
                    {t('builds.history.retryFailed')}
                  </Button>
                </Popconfirm>
              )}
              <Button
                size="small"
                disabled={previous === null}
                title={previous === null ? t('builds.history.rollbackUnavailable') : undefined}
                onClick={() => {
                  if (previous === null) {
                    return;
                  }
                  setFormFor({
                    run: {
                      id: previous.runId,
                      buildNo: buildNoOf(previous.runId),
                    },
                    initial: prefill(
                      previous,
                      t('builds.history.rollbackNotice', {
                        buildNo: buildNoOf(previous.runId) ?? previous.runId.slice(0, 8),
                      }),
                    ),
                  });
                }}
              >
                {t('builds.history.rollback')}
              </Button>
            </Space>
          );
        },
      },
    ],
    [
      t,
      when,
      buildNoOf,
      openSteps,
      setRollbackFor,
      stop,
      busy,
      setFormFor,
      prefill,
      previousSuccess,
      submit,
    ],
  );

  const releasable = runs.filter((run) => run.status === 'SUCCEEDED');
  const stepsFor =
    stepsForId === null
      ? null
      : (batches?.find((batch) => batch.id === stepsForId) ??
        history?.find((batch) => batch.id === stepsForId) ??
        stepsSnapshot);

  return (
    <>
      <Card
        title={t('builds.release.historyTitle')}
        extra={
          <Space size={8}>
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Can button="builds.run">
              <Button
                size="small"
                type="primary"
                icon={<PlayCircleOutlined />}
                disabled={releasable.length === 0}
                onClick={() => setPickerOpen(true)}
              >
                {t('builds.release.start')}
              </Button>
            </Can>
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
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          {notice === null ? null : (
            <Alert
              type="success"
              showIcon
              closable
              title={notice}
              onClose={() => setNotice(null)}
            />
          )}
          <InlineFailures
            failures={[
              readFailures.batch,
              readFailures.runs,
              readFailures.agents,
              readFailures.history,
            ]}
            onRetry={() => {
              setHistoryEpoch((value) => value + 1);
              void refresh();
            }}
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
            reading={batches}
            unreadText={
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description={t('builds.history.unread')}
              />
            }
            emptyText={
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('builds.history.empty')} />
            }
            toolbarExtra={
              <PageBar
                page={batchPage}
                marginTop={0}
                onChange={(current, size) => {
                  setPageNo(current);
                  setPageSize(size);
                }}
              />
            }
            expandable={{
              expandedRowRender: (batch) => (
                <ReadableTable
                  tableUi={false}
                  rowKey="id"
                  size="small"
                  pagination={false}
                  columns={targetColumns}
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

      <Modal
        title={t('builds.release.pickRun')}
        open={pickerOpen}
        onCancel={() => setPickerOpen(false)}
        footer={null}
      >
        <Typography.Paragraph type="secondary">
          {t('builds.release.pickRunHint')}
        </Typography.Paragraph>
        <ReadableTable
          tableUi={false}
          rowKey="id"
          size="small"
          pagination={false}
          reading={releasable}
          emptyText={
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              description={t('builds.release.pickEmpty')}
            />
          }
          columns={[
            { title: t('builds.runs.buildNo'), dataIndex: 'buildNo', width: 90 },
            {
              title: t('builds.runs.commit'),
              dataIndex: 'commitSha',
              render: (sha: string | null) =>
                sha === null ? '—' : <Typography.Text code>{sha.slice(0, 10)}</Typography.Text>,
            },
            {
              title: t('builds.runs.requestedAt'),
              dataIndex: 'requestedAtEpochMillis',
              render: (millis: number) => when(millis),
            },
            {
              title: t('common.actions'),
              key: 'pick',
              width: 110,
              render: (_: unknown, run: BuildRunSummary) => (
                <Button
                  size="small"
                  type="primary"
                  onClick={() => {
                    setPickerOpen(false);
                    setFormFor({ run: { id: run.id, buildNo: run.buildNo } });
                  }}
                >
                  {t('builds.release.pick')}
                </Button>
              ),
            },
          ]}
        />
      </Modal>

      {stepsFor === null ? null : (
        <ReleaseStepsDrawer
          key={stepsFor.id}
          config={props.config}
          runId={stepsFor.runId}
          release={stepsFor}
          agentName={agentName}
          report={props.report}
          onClose={closeSteps}
        />
      )}
      {rollbackFor === null ? null : (
        <RollbackModal
          key={rollbackFor.id}
          release={rollbackFor}
          agentName={agentName}
          report={props.report}
          onClose={() => setRollbackFor(null)}
          onDone={() => {
            setHistoryEpoch((value) => value + 1);
            void refresh();
          }}
        />
      )}
      {formFor === null ? null : (
        <ReleaseModal
          key={`${formFor.run.id}:${formFor.initial?.targets.length ?? 0}`}
          config={props.config}
          run={formFor.run}
          initial={formFor.initial}
          report={props.report}
          onClose={() => setFormFor(null)}
          onDone={() => {
            setHistoryEpoch((value) => value + 1);
            void refresh();
          }}
        />
      )}
    </>
  );
}
