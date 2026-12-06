import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Descriptions, Input, Space, Typography } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import type { UploadFile } from 'antd';
import { useCallback, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  cancelTransfer,
  isFailure,
  listTransfers,
  pullFile,
  pushFile,
  type CancelTransferAnswer,
  type Failure,
  type Page,
  type PushAnswer,
  type TransferRow,
} from '../../api/api';
import { when } from '../../utils/time';
import { PageBar } from '../../components/PageBar';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { IdentifierText } from '../../components/IdentifierText';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';
import { ledgerColumns } from './ledgerColumns';
import { PullCard, PushCard } from './PushPullCards';

/**
 * One machine's transfer ledger and the two ways to make bytes move, as the machine page's 传输 tab.
 *
 * <p>The ledger is per agent by construction (`listTransfers` names an agent), so the machine page is its
 * natural home; the old top-level screen had to make the operator pick a machine before it could show
 * anything, which was a picker in search of a page.
 */
export function TransfersPanel(props: { agentId: string; report: Reporter }) {
  const { agentId } = props;
  const onLedgerFailure = props.report('transfers-ledger');
  const onPushFailure = props.report('transfers-push');
  const onPullFailure = props.report('transfers-pull');
  const onCancelFailure = props.report('transfers-cancel');

  const [rowPage, setRowPage] = useState<Page<TransferRow> | null>(null);
  const [readFailures, setReadFailures] = useState<{ ledger?: Failure }>({});
  const rows = rowPage?.records ?? null;
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [reason, setReason] = useState('');
  const [cancelled, setCancelled] = useState<CancelTransferAnswer | null>(null);
  const [pushed, setPushed] = useState<PushAnswer | null>(null);
  const [pushing, setPushing] = useState(false);
  const [fileList, setFileList] = useState<UploadFile[]>([]);
  const [pulled, setPulled] = useState<{ filename: string; bytes: number; sha256: string } | null>(
    null,
  );
  const [pulling, setPulling] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listTransfers(agentId, pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailures({ ledger: answer });
      // The ledger keeps its rows and carries its own refusal; only a shell decision goes further.
      onLedgerFailure(escalatedFailure([answer]));
      setLoading(false);
      return false;
    }
    setReadFailures({});
    onLedgerFailure(null);
    setRowPage(answer);
    setLoading(false);
    return true;
  }, [agentId, onLedgerFailure, pageNo, pageSize]);

  const {
    refresh: refreshLedger,
    lastReadAt,
    stale,
  } = useLiveRefresh(reload, {
    // A ledger with nothing in flight is a settled answer; only a moving transfer is worth asking about again.
    active: rows?.some((row) => row.state === 'IN_FLIGHT') ?? false,
    // The ledger is paged: without the page in the subject, changing page would not ask the server again
    // and the pager would snap back to the first page.
    subject: `${agentId}:${pageNo}:${pageSize}`,
  });

  const onPush = useCallback(
    async (values: { rootId: string; path: string; replace?: boolean }) => {
      const file = fileList[0]?.originFileObj;
      if (!file) {
        onPushFailure({
          kind: 'unknown',
          code: null,
          message: { key: 'push.needFile' },
          detail: { key: 'common.noRequestSent' },
        });
        return;
      }
      setPushing(true);
      const answer = await pushFile(
        agentId,
        file,
        values.rootId,
        values.path,
        values.replace === true,
      );
      setPushing(false);
      if (isFailure(answer)) {
        onPushFailure(answer);
        return;
      }
      onPushFailure(null);
      setPushed(answer);
      setFileList([]);
      void refreshLedger();
    },
    [agentId, fileList, onPushFailure, refreshLedger],
  );

  const onPull = useCallback(
    async (values: { rootId: string; path: string }) => {
      setPulling(true);
      const answer = await pullFile(agentId, values.rootId, values.path);
      setPulling(false);
      if (isFailure(answer)) {
        onPullFailure(answer);
        return;
      }
      onPullFailure(null);
      const digest = await crypto.subtle.digest('SHA-256', await answer.blob.arrayBuffer());
      const hex = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
      setPulled({ filename: answer.filename, bytes: answer.blob.size, sha256: hex });
      const url = URL.createObjectURL(answer.blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = answer.filename;
      anchor.click();
      // Revoke on the next tick: revoking synchronously can cancel the download before the browser has
      // taken the object URL, which loses the file on some engines.
      window.setTimeout(() => URL.revokeObjectURL(url), 0);
    },
    [agentId, onPullFailure],
  );

  const onCancel = useCallback(
    async (transferId: string) => {
      const answer = await cancelTransfer(agentId, transferId, reason);
      if (isFailure(answer)) {
        onCancelFailure(answer);
        return;
      }
      onCancelFailure(null);
      setCancelled(answer);
      void refreshLedger();
    },
    [agentId, onCancelFailure, reason, refreshLedger],
  );

  const columns = ledgerColumns((transferId) => void onCancel(transferId));

  return (
    <>
      <Card
        title={t('ledger.title')}
        extra={
          <Space size={8} wrap>
            <ReadStamp lastReadAt={lastReadAt} stale={stale} />
            <Button
              size="small"
              icon={<ReloadOutlined />}
              loading={loading}
              onClick={() => void refreshLedger()}
            >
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
            onClose={() => setCancelled(null)}
          />
        ) : null}
        <Space style={{ marginBottom: 'var(--lp-space-3)' }}>
          <Input
            placeholder={t('ledger.cancelReason')}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
            style={{ width: 320 }}
          />
        </Space>
        <InlineFailures failures={[readFailures.ledger]} onRetry={() => void refreshLedger()} />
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
          toolbarExtra={
            <PageBar
              page={rowPage}
              marginTop={0}
              onChange={(current, size) => {
                setPageNo(current);
                setPageSize(size);
              }}
            />
          }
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

      <PushCard
        agentId={agentId}
        fileList={fileList}
        onFileListChange={setFileList}
        pushed={pushed}
        pushing={pushing}
        onPush={(values) => void onPush(values)}
      />
      <PullCard
        agentId={agentId}
        pulled={pulled}
        pulling={pulling}
        onPull={(values) => void onPull(values)}
      />
    </>
  );
}
