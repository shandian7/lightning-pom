// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Popconfirm, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { ReadableTable } from '../../components/ReadableTable';
import { checkUpdates, startPlatformUpgrade, type UpdateCheckView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { whenShort } from '../../utils/time';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * "Is there a newer release?" - the P1 read. One button, one answer for the platform and one row per machine.
 *
 * <p>The three platform states stay visually distinct: UNKNOWN (could not reach the source) is a warning,
 * never a green "up to date". The agent rows are the fleet's announced versions compared with the channel's
 * newest; nothing here pings a machine.
 *
 * <p>Starting an upgrade answers with the job it opened, not with the outcome - the install ends by
 * restarting the platform, so there is no response left to wait for. {@code onStarted} tells the screen to
 * turn the progress card towards that job.
 */
export function UpdateCheckCard(props: { onStarted?: () => void }) {
  const onReadFailure = useReport('update-check');
  const onWriteFailure = useReport('update-check-write');
  const [view, setView] = useState<UpdateCheckView | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    const answer = await checkUpdates();
    setLoading(false);
    if (answer && typeof answer === 'object' && 'platform' in answer) {
      setReadFailure(null);
      onReadFailure(null);
      setView(answer as UpdateCheckView);
      return;
    }
    setReadFailure(answer);
    onReadFailure(escalatedFailure([answer]));
  }, [onReadFailure, setReadFailure]);

  useEffect(() => {
    void load();
  }, [load]);

  const onStarted = props.onStarted;
  const start = useCallback(async () => {
    setLoading(true);
    const answer = await startPlatformUpgrade();
    setLoading(false);
    if (answer !== null && typeof answer === 'object' && 'id' in answer) {
      onWriteFailure(null);
      onStarted?.();
      await load();
      return;
    }
    onWriteFailure(answer);
  }, [load, onStarted, onWriteFailure]);

  const platform = view?.platform;
  const statusTag =
    platform === undefined ? null : (
      <Tag
        color={
          platform.status === 'AVAILABLE'
            ? 'orange'
            : platform.status === 'UP_TO_DATE'
              ? 'green'
              : 'warning'
        }
      >
        {t(
          platform.status === 'AVAILABLE'
            ? 'upgrades.check.available'
            : platform.status === 'UP_TO_DATE'
              ? 'upgrades.check.upToDate'
              : 'upgrades.check.unknown',
        )}
      </Tag>
    );

  const columns: TableProps<UpdateCheckView['agents'][number]>['columns'] = useMemo(
    () => [
      { title: t('common.name'), dataIndex: 'name', key: 'name' },
      { title: t('upgrades.check.current'), dataIndex: 'currentVersion', key: 'currentVersion' },
      { title: t('upgrades.check.latest'), dataIndex: 'latestVersion', key: 'latestVersion' },
      {
        title: t('common.status'),
        key: 'behind',
        render: (_: unknown, row: UpdateCheckView['agents'][number]) => (
          <Tag color={row.behind ? 'orange' : 'green'}>
            {t(row.behind ? 'upgrades.check.behind' : 'upgrades.check.current')}
          </Tag>
        ),
      },
    ],
    [t],
  );

  return (
    <Card
      title={t('upgrades.check.title')}
      extra={
        <Space size={8}>
          {view === null ? null : (
            <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
              {t('upgrades.check.checkedAt', { at: whenShort(view.checkedAt) })}
            </Typography.Text>
          )}
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load()}
          >
            {t('upgrades.check.run')}
          </Button>
        </Space>
      }
    >
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      {platform === undefined ? (
        <Typography.Text type="secondary">{t('upgrades.check.empty')}</Typography.Text>
      ) : (
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          <Space size={8} wrap>
            {statusTag}
            <Typography.Text>
              {platform.currentVersion}
              {platform.latest === null ? '' : ` → ${platform.latest.version}`}
            </Typography.Text>
            {platform.status === 'AVAILABLE' ? (
              // Starting the install ends in the platform restarting itself - the one write here with no
              // response left to wait for - so it asks first rather than on a stray click.
              <Popconfirm
                title={t('upgrades.check.startConfirm')}
                okText={t('upgrades.check.start')}
                cancelText={t('common.rethink')}
                onConfirm={() => void start()}
              >
                <Button size="small" type="primary" danger loading={loading}>
                  {t('upgrades.check.start')}
                </Button>
              </Popconfirm>
            ) : null}
          </Space>
          {platform.detail.length > 0 ? (
            <Alert type="warning" showIcon title={platform.detail} />
          ) : null}
          {view === null ? null : (
            <ReadableTable
              tableId="upgrade-check-agents"
              rowKey="agentId"
              size="small"
              pagination={false}
              columns={columns}
              reading={view.agents}
              emptyText={t('upgrades.check.agentsEmpty')}
              scroll={{ y: 240 }}
            />
          )}
        </Space>
      )}
    </Card>
  );
}
