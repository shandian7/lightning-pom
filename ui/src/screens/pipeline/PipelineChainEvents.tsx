import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Pagination, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  listPipelineChainEvents,
  type Page,
  type PipelineChainEventState,
  type PipelineChainEventView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { useMemo } from 'react';
import { chainEventStateKey, statusColor } from './i18n/labels';
import { useReadFailure } from '../../hooks/useReadFailure';

export function PipelineChainEvents(props: { runId: string; report: Reporter }) {
  const onReadFailure = props.report('pipeline-chain-events-read');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineChainEventView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(10);
  const [loading, setLoading] = useState(true);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineChainEvents(props.runId, current, size);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailureRef.current(escalatedFailure([answer]));
    } else {
      setReadFailure(null);
      setPage(answer);
      onReadFailureRef.current(null);
    }
    setLoading(false);
  }, [props.runId, current, size, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const columns = useMemo(
    () => [
      {
        title: t('pipelines.chains.events.state'),
        dataIndex: 'state',
        key: 'state',
        render: (state: PipelineChainEventState) => (
          <Tag color={statusColor(state)}>{t(chainEventStateKey(state))}</Tag>
        ),
      },
      {
        title: t('pipelines.chains.events.reason'),
        dataIndex: 'reason',
        key: 'reason',
        render: (reason: string | null) => reason ?? '—',
      },
      {
        title: t('pipelines.chains.events.downstream'),
        dataIndex: 'downstreamRunId',
        key: 'downstreamRunId',
        // The link names the downstream pipeline when this tenant owns that definition. A grant-based chain
        // points at a definition only the authorized projection may read, so there the run id stays as text.
        render: (runId: string | null, event: PipelineChainEventView) => {
          if (runId === null) return '—';
          return (
            <Typography.Link href={`#/pipelines/runs/${event.downstreamDefinitionId}/${runId}`}>
              {event.downstreamPipelineName ?? <IdentifierText id={runId} />}
            </Typography.Link>
          );
        },
      },
      {
        title: t('pipelines.chains.events.attempts'),
        dataIndex: 'attempts',
        key: 'attempts',
      },
      {
        title: t('pipelines.chains.events.created'),
        dataIndex: 'createdAtEpochMillis',
        key: 'createdAtEpochMillis',
        render: (value: number) => when(value),
      },
    ],
    [t, statusColor, chainEventStateKey, when],
  );

  return (
    <Card
      title={t('pipelines.chains.events.title')}
      extra={<Button icon={<ReloadOutlined />} loading={loading} onClick={() => void reload()} />}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
        <ReadableTable
          tableId="pipeline-chain-events"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.chains.events.unread')} />}
          emptyText={<Empty description={t('pipelines.chains.events.empty')} />}
          columns={columns}
          pagination={false}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(nextCurrent, nextSize) => {
                setCurrent(nextCurrent);
                setSize(nextSize);
              }}
            />
          }
        />
      </Space>
    </Card>
  );
}
