import { Card, Empty, type TableProps } from 'antd';
import type { AuditEntry } from '../../api/api';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { Pending } from './Pending';

export function ActivityCard(props: { loading: boolean; entries: AuditEntry[] | null }) {
  // Resolve labels during render so a language or pseudo-localisation switch updates the table headings.
  const activityColumns: TableProps<AuditEntry>['columns'] = [
    {
      title: t('chain.occurredAt'),
      dataIndex: 'occurredAtEpochMillis',
      key: 'at',
      width: 170,
      render: when,
    },
    { title: t('chain.actor'), dataIndex: 'actor', key: 'actor', width: 180, ellipsis: true },
    { title: t('chain.action'), dataIndex: 'action', key: 'action', ellipsis: true },
    { title: t('chain.target'), dataIndex: 'target', key: 'target', ellipsis: true },
  ];

  return (
    <Card title={t('home.activity.title')} style={{ marginTop: 'var(--lp-space-4)' }}>
      {props.entries === null ? (
        <Pending loading={props.loading} rows={6}>
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('home.unread')} />
        </Pending>
      ) : (
        <ReadableTable<AuditEntry>
          tableId="home-activity"
          rowKey="seq"
          size="small"
          pagination={false}
          columns={activityColumns}
          reading={props.entries}
          emptyText={t('home.activity.empty')}
          scroll={{ x: 760 }}
        />
      )}
    </Card>
  );
}
