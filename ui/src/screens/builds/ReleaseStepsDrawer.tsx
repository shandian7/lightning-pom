// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Drawer, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  listBuildReleaseSteps,
  type BuildConfigView,
  type BuildReleaseStepView,
  type BuildReleaseView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { ReadableTable } from '../../components/ReadableTable';
import { when } from '../../utils/time';
import { t, type MessageKey } from '../../i18n/i18n';
import { STEP_STATUS_COLOR } from './constants';
import { useReadFailure } from '../../hooks/useReadFailure';

const STEP_POLL_MILLIS = 1_500;
const PAGE_LIMIT = 200;
/** Ten pages is more than one terminal read can need. */
const MAX_PAGES = 10;
/** The drawer keeps a tail window across polls: an hours-long release would otherwise grow without bound. */
const MAX_STEPS = 5_000;

/**
 * One release batch's structured steps, read with a cursor.
 *
 * <p>The log is append-only and the drawer only appends: `after` is the last sequence it holds, so a poll
 * that repeats or a drawer reopened on the same batch cannot show a line twice. Shared pulls name no target;
 * every other step names the machine and the directory it belongs to.
 */
export function ReleaseStepsDrawer(props: {
  config: BuildConfigView;
  runId: string;
  release: BuildReleaseView;
  agentName: (id: string) => string;
  onClose: () => void;
}) {
  const onReadFailure = useReport('build-release-steps');
  const [readFailure, setReadFailure] = useReadFailure();
  const [steps, setSteps] = useState<BuildReleaseStepView[] | null>(null);
  const [loading, setLoading] = useState(true);
  const cursor = useRef(0);
  const reading = useRef(false);
  // The tail window drops older steps; the count is kept so the drawer can say so instead of quietly
  // showing a prefix-less list as if it were the whole release.
  const droppedRef = useRef(0);
  const [dropped, setDropped] = useState(0);

  const read = useCallback(async (): Promise<void> => {
    if (reading.current) {
      return;
    }
    reading.current = true;
    try {
      for (let page = 0; page < MAX_PAGES; page += 1) {
        const answer = await listBuildReleaseSteps(props.config.id, props.runId, props.release.id, {
          after: cursor.current,
          limit: PAGE_LIMIT,
        });
        if (isFailure(answer)) {
          setReadFailure(answer);
          onReadFailure(escalatedFailure([answer]));
          return;
        }
        setReadFailure(null);
        onReadFailure(null);
        if (answer.length === 0) {
          // An empty first answer is a real read, not "not read yet": it must leave the unread
          // sentence behind so the drawer can say the batch has no steps.
          setSteps((held) => held ?? []);
          return;
        }
        const last = answer[answer.length - 1];
        if (last !== undefined) {
          cursor.current = last.sequence;
        }
        setSteps((held) => {
          const merged = [...(held ?? []), ...answer];
          if (merged.length <= MAX_STEPS) {
            return merged;
          }
          droppedRef.current += merged.length - MAX_STEPS;
          return merged.slice(merged.length - MAX_STEPS);
        });
        setDropped(droppedRef.current);
        if (answer.length < PAGE_LIMIT) {
          return;
        }
      }
    } finally {
      reading.current = false;
      setLoading(false);
    }
  }, [onReadFailure, props.config.id, props.release.id, props.runId, setReadFailure]);

  useEffect(() => {
    cursor.current = 0;
    setSteps([]);
    void read();
  }, [read]);

  const running = props.release.status === 'RUNNING';
  useEffect(() => {
    if (!running) {
      return undefined;
    }
    const tick = () => {
      if (document.visibilityState === 'visible') {
        void read();
      }
    };
    const timer = setInterval(tick, STEP_POLL_MILLIS);
    return () => clearInterval(timer);
  }, [read, running]);

  const columns: TableProps<BuildReleaseStepView>['columns'] = useMemo(
    () => [
      {
        title: t('builds.steps.time'),
        dataIndex: 'occurredAtEpochMillis',
        key: 'occurredAtEpochMillis',
        width: 170,
        render: (millis: number) => when(millis),
      },
      {
        title: t('builds.steps.target'),
        dataIndex: 'targetId',
        key: 'targetId',
        width: 220,
        render: (_: string | null, step: BuildReleaseStepView) =>
          step.agentId === null ? (
            <Typography.Text type="secondary">{t('builds.steps.shared')}</Typography.Text>
          ) : (
            <span>
              {props.agentName(step.agentId)} · {step.rootId}/{step.targetPath}
            </span>
          ),
      },
      {
        title: t('builds.steps.step'),
        dataIndex: 'step',
        key: 'step',
        width: 130,
        render: (step: BuildReleaseStepView['step']) => t(`builds.steps.kind.${step}`),
      },
      {
        title: t('builds.steps.status'),
        dataIndex: 'status',
        key: 'status',
        width: 110,
        render: (status: BuildReleaseStepView['status']) => (
          <Tag color={STEP_STATUS_COLOR[status]}>
            {t(`builds.stepStatus.${status}` as MessageKey)}
          </Tag>
        ),
      },
      {
        title: t('builds.steps.detail'),
        dataIndex: 'detail',
        key: 'detail',
        render: (detail: string | null) => detail ?? '—',
      },
    ],
    [t, when, props.agentName],
  );

  return (
    <Drawer
      title={t('builds.steps.title', { status: props.release.status })}
      open
      size={820}
      onClose={props.onClose}
      extra={
        <Button size="small" loading={loading} onClick={() => void read()}>
          {t('common.refresh')}
        </Button>
      }
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <InlineFailures failures={[readFailure]} onRetry={() => void read()} />
        {dropped > 0 ? (
          <Alert
            type="warning"
            showIcon
            title={t('builds.steps.tailTruncated', { count: dropped })}
          />
        ) : null}
        <ReadableTable
          tableId="build-release-steps"
          rowKey="sequence"
          size="small"
          pagination={false}
          tableLayout="fixed"
          scroll={{ x: 800 }}
          columns={columns}
          reading={steps}
          unreadText={t('builds.steps.unread')}
          emptyText={t('builds.steps.empty')}
        />
        {running ? (
          <Typography.Text type="secondary">{t('builds.steps.running')}</Typography.Text>
        ) : (
          <Typography.Text type="secondary">{t('builds.steps.closed')}</Typography.Text>
        )}
      </Space>
    </Drawer>
  );
}
