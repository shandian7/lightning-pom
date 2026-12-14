import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Descriptions, Drawer, Flex, Space, Tag } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  getScriptRun,
  isFailure,
  listScriptRuns,
  type CommandRun,
  type Failure,
  type Page,
  type ScriptRunRow,
  type ScriptRunStatus,
  type ScriptView,
} from '../../api/api';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { ActorName } from '../../components/ActorName';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { t, type MessageKey } from '../../i18n/i18n';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';
import { STATUS_COLOR } from './constants';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * One script's history, newest first. The run row is written after the dispatch returns, so a run still
 * in flight is absent by construction - the panel says so instead of letting an empty table read as
 * "never ran". The command id is the handle the existing abort route understands.
 */
export function ScriptHistory(props: {
  script: ScriptView;
  report: Reporter;
  autoOpenRunId?: string | null;
  onOpenRun?: (runId: string) => void;
  onCloseRun?: () => void;
}) {
  const onFailure = props.report('script-history');
  const [rowPage, setRowPage] = useState<Page<ScriptRunRow> | null>(null);
  const [readFailures, setReadFailures] = useState<{ history?: Failure }>({});
  const [openRunId, setOpenRunId] = useState<string | null>(props.autoOpenRunId ?? null);
  const rows = rowPage?.records ?? null;
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    setOpenRunId(props.autoOpenRunId ?? null);
  }, [props.autoOpenRunId, props.script.id]);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listScriptRuns(props.script.id, pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailures({ history: answer });
      // The history table keeps its rows and owns the refusal; only a shell decision goes further.
      onFailure(escalatedFailure([answer]));
      setLoading(false);
      return false;
    }
    setReadFailures({});
    onFailure(null);
    setRowPage(answer);
    setLoading(false);
    return true;
  }, [onFailure, props.script.id, pageNo, pageSize]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: `${props.script.id}:${pageNo}:${pageSize}`,
  });

  const columns: TableProps<ScriptRunRow>['columns'] = useMemo(
    () => [
      {
        title: t('common.status'),
        dataIndex: 'status',
        key: 'status',
        width: 120,
        render: (value: ScriptRunStatus) => (
          <Tag color={STATUS_COLOR[value]}>{t(`scripts.status.${value}` as MessageKey)}</Tag>
        ),
      },
      {
        title: t('result.exitCode'),
        dataIndex: 'exitCode',
        key: 'exitCode',
        width: 90,
        render: (value: number | null) => (value === null ? '—' : value),
      },
      {
        title: t('scripts.history.actor'),
        dataIndex: 'actor',
        key: 'actor',
        width: 180,
        render: (value: string) => <ActorName actor={value} />,
      },
      {
        title: t('scripts.history.startedAt'),
        dataIndex: 'startedAtEpochMillis',
        key: 'startedAt',
        width: 180,
        render: when,
      },
      {
        title: t('common.commandId'),
        dataIndex: 'commandId',
        key: 'commandId',
        render: (value: string) => <IdentifierText id={value} copyable />,
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 110,
        render: (_: unknown, row: ScriptRunRow) => (
          <Button
            size="small"
            onClick={() => {
              if (props.onOpenRun) props.onOpenRun(row.id);
              else setOpenRunId(row.id);
            }}
          >
            {t('common.detail')}
          </Button>
        ),
      },
    ],
    [t, STATUS_COLOR, when, props.onOpenRun, setOpenRunId],
  );

  return (
    <Card
      title={t('scripts.history.title', { name: props.script.name })}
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
        <Alert type="info" showIcon title={t('scripts.history.caveat')} />
        <InlineFailures failures={[readFailures.history]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="script-runs"
          rowKey="id"
          size="small"
          pagination={false}
          columns={columns}
          loading={loading && rows === null}
          reading={rows}
          unreadText={t('scripts.history.unread')}
          emptyText={t('scripts.history.empty')}
          scroll={{ x: 760 }}
          toolbarExtra={
            <PageBar
              page={rowPage}
              marginTop={0}
              onChange={(current, size) => {
                setPageNo(current);
                setPageSize(size);
              }}
            />
          }
        />
      </Flex>
      {openRunId !== null ? (
        <ScriptRunDrawer
          script={props.script}
          runId={openRunId}
          report={props.report}
          onClose={() => {
            setOpenRunId(null);
            props.onCloseRun?.();
          }}
        />
      ) : null}
    </Card>
  );
}

function ScriptRunDrawer(props: {
  script: ScriptView;
  runId: string;
  report: Reporter;
  onClose: () => void;
}) {
  const [run, setRun] = useState<CommandRun | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [attempt, setAttempt] = useState(0);
  const [loading, setLoading] = useState(true);
  const onFailure = props.report('script-run');

  useEffect(() => {
    let live = true;
    setLoading(true);
    void getScriptRun(props.script.id, props.runId).then((answer) => {
      if (!live) return;
      setLoading(false);
      if (isFailure(answer)) {
        setReadFailure(answer);
        // The run's drawer owns the refusal; only a shell decision still reaches the alert region.
        onFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailure(null);
      onFailure(null);
      setRun(answer);
    });
    return () => {
      live = false;
    };
  }, [onFailure, props.script.id, props.runId, attempt, setReadFailure]);

  return (
    <Drawer
      title={t('scripts.history.title', { name: props.script.name })}
      open
      onClose={props.onClose}
    >
      <InlineFailures failures={[readFailure]} onRetry={() => setAttempt((value) => value + 1)} />
      {run === null ? (
        <Alert type="info" title={loading ? t('app.loadingScreen') : t('scripts.detail.unread')} />
      ) : (
        <Descriptions
          column={1}
          items={[
            { key: 'status', label: t('common.status'), children: <Tag>{run.status}</Tag> },
            { key: 'exit', label: t('result.exitCode'), children: run.exitCode ?? '—' },
            {
              key: 'command',
              label: t('common.commandId'),
              children: <IdentifierText id={run.commandId} copyable />,
            },
            {
              key: 'agent',
              label: t('pipelines.agent'),
              children: <IdentifierText id={run.agentId} copyable />,
            },
            { key: 'stdout', label: t('scripts.history.stdoutBytes'), children: run.stdoutBytes },
            { key: 'stderr', label: t('scripts.history.stderrBytes'), children: run.stderrBytes },
            {
              key: 'failure',
              label: t('scripts.history.failureReason'),
              children: run.failureReason ?? '—',
            },
            {
              key: 'started',
              label: t('scripts.history.startedAt'),
              children: run.startedAtEpochMillis == null ? '—' : when(run.startedAtEpochMillis),
            },
            {
              key: 'finished',
              label: t('scripts.history.finishedAt'),
              children: run.finishedAtEpochMillis == null ? '—' : when(run.finishedAtEpochMillis),
            },
          ]}
        />
      )}
    </Drawer>
  );
}
