import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Descriptions, Input, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { CancelTransferAnswer, Failure, Page, TransferRow } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';

/** The transfer ledger card: refresh, cancellation reason, refusal and the expandable rows. */
export function TransfersLedgerCard(props: {
  rowPage: Page<TransferRow> | null;
  rows: TransferRow[] | null;
  loading: boolean;
  reason: string;
  onReasonChange: (reason: string) => void;
  cancelled: CancelTransferAnswer | null;
  onDismissCancelled: () => void;
  readFailure: Failure | undefined;
  columns: TableProps<TransferRow>['columns'];
  onRefresh: () => void;
  lastReadAt: Date | null;
  stale: boolean;
  onPageChange: (current: number, size: number) => void;
}) {
  const {
    rowPage,
    rows,
    loading,
    reason,
    onReasonChange,
    cancelled,
    onDismissCancelled,
    readFailure,
    columns,
    onRefresh,
    lastReadAt,
    stale,
    onPageChange,
  } = props;
  return (
    <Card
      title={t('ledger.title')}
      extra={
        <Space size={8} wrap>
          <ReadStamp lastReadAt={lastReadAt} stale={stale} />
          <Button size="small" icon={<ReloadOutlined />} loading={loading} onClick={onRefresh}>
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <Alert
        type="info"
        showIcon
        title={t('ledger.noPushChannel')}
        style={{ marginBottom: 'var(--lp-space-3)' }}
      />
      {cancelled !== null ? (
        <Alert
          type="warning"
          showIcon
          closable
          title={t('ledger.cancelled')}
          description={cancelled.detail}
          style={{ marginBottom: 'var(--lp-space-3)' }}
          onClose={onDismissCancelled}
        />
      ) : null}
      <Space style={{ marginBottom: 'var(--lp-space-3)' }}>
        <Input
          placeholder={t('ledger.cancelReason')}
          value={reason}
          onChange={(e) => onReasonChange(e.target.value)}
          style={{ width: 320 }}
        />
      </Space>
      <InlineFailures failures={[readFailure]} onRetry={onRefresh} />
      <ReadableTable
        tableId="transfers"
        rowKey="transferId"
        size="small"
        pagination={false}
        loading={loading}
        tableLayout="fixed"
        scroll={{ x: 1100 }}
        columns={columns}
        reading={rows ?? null}
        unreadText={t('ledger.loading')}
        emptyText={t('ledger.empty')}
        toolbarExtra={<PageBar page={rowPage} marginTop={0} onChange={onPageChange} />}
        expandable={{
          expandedRowRender: (row) => (
            <Descriptions column={1} size="small">
              <Descriptions.Item label={t('ledger.transferId')}>
                <IdentifierText id={row.transferId} copyable />
              </Descriptions.Item>
              <Descriptions.Item label={t('ledger.pathDigest')}>
                <Typography.Text code>{row.pathDigest}</Typography.Text>
              </Descriptions.Item>
              <Descriptions.Item label={t('ledger.openedAt')}>
                {when(row.openedAtEpochMillis)}
              </Descriptions.Item>
              <Descriptions.Item label={t('ledger.updatedAt')}>
                {when(row.updatedAtEpochMillis)}
              </Descriptions.Item>
              <Descriptions.Item label={t('ledger.progressAtFull')}>
                {when(row.progressAtEpochMillis)}
              </Descriptions.Item>
              <Descriptions.Item label={t('common.detail')}>
                {row.detail.length > 0 ? row.detail : t('common.empty')}
              </Descriptions.Item>
            </Descriptions>
          ),
        }}
      />
    </Card>
  );
}
