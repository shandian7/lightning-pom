import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Progress, Space, Table, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { isFailure, listUpgradeJobs, type UpgradeJobView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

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
export function UpgradeJobsCard(props: {
  target: 'PLATFORM' | 'AGENT';
  report: Reporter;
  refresh?: number;
}) {
  const onFailure = props.report('upgrade-jobs');
  const [rows, setRows] = useState<UpgradeJobView[] | null>(null);
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    const answer = await listUpgradeJobs(props.target);
    setLoading(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    setRows(answer);
  }, [onFailure, props.target]);

  useEffect(() => {
    void load();
  }, [load, props.refresh]);

  const moving = rows?.some((row) => row.inFlight) ?? false;
  useEffect(() => {
    if (!moving) {
      return undefined;
    }
    const timer = window.setInterval(() => void load(), 3_000);
    return () => window.clearInterval(timer);
  }, [moving, load]);

  const columns: TableProps<UpgradeJobView>['columns'] = [
    {
      title: t('upgrades.job.stage'),
      dataIndex: 'stage',
      key: 'stage',
      width: 130,
      render: (stage: string) => <Tag>{stage}</Tag>,
    },
    {
      title: t('upgrades.job.progress'),
      key: 'progress',
      width: 180,
      render: (_: unknown, row) => (
        <Space size={8}>
          <Progress
            percent={row.percent}
            size="small"
            status={row.stage === 'FAILED' || row.stage === 'ROLLED_BACK' ? 'exception' : 'normal'}
          />
        </Space>
      ),
    },
    {
      title: t('upgrades.job.version'),
      key: 'version',
      render: (_: unknown, row) => `${row.fromVersion} → ${row.toVersion}`,
    },
    { title: t('common.name'), dataIndex: 'packageName', key: 'packageName', ellipsis: true },
    {
      title: t('chain.occurredAt'),
      dataIndex: 'updatedAt',
      key: 'updatedAt',
      width: 180,
      render: (v: string) => when(v),
    },
  ];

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
      {rows === null ? (
        <Typography.Text type="secondary">{t('upgrades.job.empty')}</Typography.Text>
      ) : (
        <Table<UpgradeJobView>
          rowKey="id"
          size="small"
          pagination={false}
          loading={loading}
          columns={columns}
          dataSource={rows}
          locale={{ emptyText: t('upgrades.job.empty') }}
          scroll={{ x: 720 }}
        />
      )}
    </Card>
  );
}
