// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Empty } from 'antd';
import { useEffect, useRef, useState } from 'react';
import {
  isFailure,
  listPipelineChainEventsForChain,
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

export function ChainRecentEvents(props: { chainId: string }) {
  const onReadFailure = useReport('pipeline-chain-events');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [readFailure, setReadFailure] = useReadFailure();
  const [readEpoch, setReadEpoch] = useState(0);
  const [page, setPage] = useState<Page<PipelineChainEventView> | null>(null);

  useEffect(() => {
    let live = true;
    void listPipelineChainEventsForChain(props.chainId, 1, 5).then((answer) => {
      if (!live) return;
      if (isFailure(answer)) {
        setReadFailure(answer);
        onReadFailureRef.current(escalatedFailure([answer]));
      } else if (Array.isArray(answer.records)) {
        setReadFailure(null);
        setPage(answer);
        onReadFailureRef.current(null);
      } else {
        setPage({ records: [], total: 0, current: 1, size: 5, pages: 0 });
      }
    });
    return () => {
      live = false;
    };
  }, [props.chainId, readEpoch, setReadFailure]);

  return (
    <>
      <InlineFailures failures={[readFailure]} onRetry={() => setReadEpoch((value) => value + 1)} />
      <ReadableTable
        tableUi={false}
        size="small"
        rowKey="id"
        loading={page === null}
        reading={page?.records ?? null}
        emptyText={<Empty description={t('pipelines.chains.events.empty')} />}
        pagination={false}
        columns={chainEventColumns()}
      />
    </>
  );
}
