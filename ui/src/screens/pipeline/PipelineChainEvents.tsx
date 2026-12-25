// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Pagination, Space } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  listPipelineChainEvents,
  type Page,
  type PipelineChainEventView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReadFailure } from '../../hooks/useReadFailure';
import { t } from '../../i18n/i18n';
import { chainEventColumns } from './chainEventColumns';

export function PipelineChainEvents(props: { runId: string }) {
  const onReadFailure = useReport('pipeline-chain-events-read');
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

  const columns = useMemo(() => chainEventColumns(), []);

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
