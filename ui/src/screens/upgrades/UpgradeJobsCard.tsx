// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Progress, Space, Spin, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useMemo, useRef, useState } from 'react';
import { isFailure, listUpgradeJobs, type UpgradeJobView } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { t, type MessageKey } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { useReadFailure } from '../../hooks/useReadFailure';

/** Mirrors the control plane's UpgradeStage enum; an unknown value renders as received, never as a raw key. */
const UPGRADE_STAGES = new Set([
  'PENDING',
  'DOWNLOADING',
  'VERIFYING',
  'STAGED',
  'APPLYING',
  'SWAPPING',
  'HEALTH_CHECK',
  'SUCCEEDED',
  'FAILED',
  'ROLLED_BACK',
  'CANCELLED',
]);

/**
 * The progress face: one row per attempt with its stage and percentage.
 *
 * <p>A settled job stops the poll - there is nothing left to wait for - while any in-flight job keeps the
 * card asking. The executor writes stages through the store; this card is the only thing the operator sees.
 *
 * <p>{@code refresh} is the signal that an upgrade was just started elsewhere on this screen. Without it the
 * card would sit idle on the rows it read at mount and never notice the job that button opened, because the
 * poll only runs once something is already in flight.
 */
export function UpgradeJobsCard(props: { target: 'PLATFORM' | 'AGENT'; refresh?: number }) {
  const onFailure = useReport('upgrade-jobs');
  const [rows, setRows] = useState<UpgradeJobView[] | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(false);
  const targetRef = useRef(props.target);
  targetRef.current = props.target;
  const generation = useRef(0);

  const load = useCallback(async (): Promise<boolean> => {
    const target = props.target;
    const current = ++generation.current;
    setLoading(true);
    const answer = await listUpgradeJobs(target);
    if (generation.current !== current || targetRef.current !== target) {
      return false;
    }
    setLoading(false);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onFailure(escalatedFailure([answer]));
      return false;
    }
    setReadFailure(null);
    onFailure(null);
    setRows(answer);
    return true;
  }, [onFailure, props.target, setReadFailure]);

  const moving = rows?.some((row) => row.inFlight) ?? false;
  useLiveRefresh(load, {
    subject: `${props.target}:${props.refresh ?? 0}`,
    active: moving,
    pollMillis: 3_000,
  });

  const columns: TableProps<UpgradeJobView>['columns'] = useMemo(
    () => [
      {
        title: t('upgrades.job.stage'),
        dataIndex: 'stage',
        key: 'stage',
        width: 130,
        render: (stage: string) => (
          <Tag>
            {UPGRADE_STAGES.has(stage) ? t(`upgrades.stage.${stage}` as MessageKey) : stage}
          </Tag>
        ),
      },
      {
        title: t('upgrades.job.progress'),
        key: 'progress',
        width: 180,
        render: (_: unknown, row: UpgradeJobView) => (
          <Space size={8}>
            <Progress
              percent={row.percent}
              size="small"
              status={
                row.stage === 'FAILED' || row.stage === 'ROLLED_BACK' ? 'exception' : 'normal'
              }
            />
          </Space>
        ),
      },
      {
        title: t('upgrades.job.version'),
        key: 'version',
        render: (_: unknown, row: UpgradeJobView) => `${row.fromVersion} → ${row.toVersion}`,
      },
      { title: t('common.name'), dataIndex: 'packageName', key: 'packageName', ellipsis: true },
      {
        title: t('chain.occurredAt'),
        dataIndex: 'updatedAt',
        key: 'updatedAt',
        width: 180,
        render: (v: string) => when(v),
      },
    ],
    [t, UPGRADE_STAGES, when],
  );

  return (
    <Card
      title={t('upgrades.job.title')}
      extra={
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void load()}
        >
          {t('common.refresh')}
        </Button>
      }
    >
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      {rows === null ? (
        // Before the first answer the card used to say "no upgrade jobs", which is the sentence for a
        // real empty answer; an unread first paint now says it is still reading.
        loading ? (
          <Spin description={t('upgrades.job.unread')} />
        ) : (
          <Typography.Text type="secondary">{t('upgrades.job.unread')}</Typography.Text>
        )
      ) : (
        <ReadableTable<UpgradeJobView>
          tableId="upgrade-jobs"
          rowKey="id"
          size="small"
          pagination={false}
          loading={loading}
          columns={columns}
          reading={rows}
          emptyText={t('upgrades.job.empty')}
          scroll={{ x: 720 }}
        />
      )}
    </Card>
  );
}
