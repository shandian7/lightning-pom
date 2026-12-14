import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Descriptions, Empty, Segmented, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { isFailure, readUsage, type UsageDay, type UsageView } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import type { Reporter } from '../../components/FailureAlert';
import { ReadableTable } from '../../components/ReadableTable';
import { TrendChart } from '../../components/charts/HomeCharts';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

/** The tenant's usage picture (M15-8): current rows and a 7/30-day event timeline. */
export function UsageCard(props: { report: Reporter }) {
  const onFailureRef = useRef(props.report('usage'));
  onFailureRef.current = props.report('usage');
  const [days, setDays] = useState(30);
  const [view, setView] = useState<UsageView | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(false);

  const load = useCallback(
    async (window: number) => {
      setLoading(true);
      const answer = await readUsage(window);
      setLoading(false);
      if (isFailure(answer)) {
        setReadFailure(answer);
        onFailureRef.current(escalatedFailure([answer]));
        return;
      }
      setReadFailure(null);
      onFailureRef.current(null);
      setView(answer);
    },
    [setReadFailure],
  );

  useEffect(() => {
    void load(days);
  }, [days, load]);

  const columns: TableProps<UsageDay>['columns'] = useMemo(
    () => [
      { title: t('usage.day'), dataIndex: 'day', key: 'day' },
      { title: t('usage.builds'), dataIndex: 'builds', key: 'builds', width: 110 },
      { title: t('usage.transfers'), dataIndex: 'transfers', key: 'transfers', width: 110 },
      { title: t('usage.alerts'), dataIndex: 'alerts', key: 'alerts', width: 110 },
    ],
    [t],
  );

  return (
    <Card
      title={t('usage.title')}
      extra={
        <Space size={8}>
          <Segmented
            size="small"
            value={days}
            onChange={(value) => setDays(Number(value))}
            options={[
              { label: '7d', value: 7 },
              { label: '30d', value: 30 },
            ]}
          />
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load(days)}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures failures={[readFailure]} onRetry={() => void load(days)} />
      {view === null ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('usage.empty')} />
      ) : (
        <>
          <Descriptions size="small" column={5} style={{ marginBottom: 'var(--lp-space-3)' }}>
            <Descriptions.Item label={t('usage.agents')}>{view.current.agents}</Descriptions.Item>
            <Descriptions.Item label={t('usage.scripts')}>{view.current.scripts}</Descriptions.Item>
            <Descriptions.Item label={t('usage.builds')}>{view.current.builds}</Descriptions.Item>
            <Descriptions.Item label={t('usage.transfers')}>
              {view.current.transfers}
            </Descriptions.Item>
            <Descriptions.Item label={t('usage.alerts')}>{view.current.alerts}</Descriptions.Item>
          </Descriptions>
          <TrendChart timeline={view.timeline} days={days} height={260} />
          <ReadableTable
            tableId="audit-usage"
            rowKey="day"
            size="small"
            pagination={false}
            columns={columns}
            reading={[...view.timeline].reverse()}
            emptyText={t('usage.empty')}
            scroll={{ y: 260 }}
          />
          <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
            {t('usage.explainer')}
          </Typography.Text>
        </>
      )}
    </Card>
  );
}
