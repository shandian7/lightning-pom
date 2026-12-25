// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Pagination, Radio, Space } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  approvePipelineTemplateShare,
  isFailure,
  listPipelineTemplateShares,
  revokePipelineTemplateShare,
  type Page,
  type PipelineTemplateShareView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { useReadFailure } from '../../hooks/useReadFailure';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { AcceptShareInviteModal } from './AcceptShareInviteModal';
import { shareColumns } from './shareColumns';

export { asInviteFailure, InviteCodeReveal } from './inviteReveal';
export { ShareTemplateModal } from './ShareTemplateModal';
export { AcceptShareInviteModal } from './AcceptShareInviteModal';

/** The library's cross-tenant area: incoming approvals, outgoing revocations, and the invite-code intake. */
export function PipelineTemplateShares() {
  const onReadFailure = useReport('pipeline-template-shares-read');
  const onWriteFailure = useReport('pipeline-template-shares-write');
  const [direction, setDirection] = useState<'INBOUND' | 'OUTBOUND'>('INBOUND');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineTemplateShareView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<string | null>(null);
  const [accepting, setAccepting] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineTemplateShares(direction, undefined, current, size);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setReadFailure(null);
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [direction, current, size, onReadFailure, setReadFailure]);

  const { refresh, lastReadAt } = useLiveRefresh(reload);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  const act = useCallback(
    async (share: PipelineTemplateShareView, action: 'approve' | 'revoke') => {
      setBusy(share.id);
      const answer =
        action === 'approve'
          ? await approvePipelineTemplateShare(share.id)
          : await revokePipelineTemplateShare(share.id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const columns = useMemo(() => shareColumns({ direction, busy, act }), [direction, busy, act]);

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <h2 className="lp-detail-title">{t('pipelines.shares.title')}</h2>
          <Radio.Group
            value={direction}
            onChange={(event) => {
              setDirection(event.target.value as 'INBOUND' | 'OUTBOUND');
              setCurrent(1);
            }}
            options={[
              { value: 'INBOUND', label: t('pipelines.shares.incoming') },
              { value: 'OUTBOUND', label: t('pipelines.shares.outgoing') },
            ]}
            optionType="button"
          />
          <Can action="MANAGE_PIPELINE_TEMPLATES">
            <Button onClick={() => setAccepting(true)}>{t('pipelines.shares.accept.title')}</Button>
          </Can>
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
          <span>{lastReadAt?.toLocaleString() ?? ''}</span>
        </Space>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-template-shares"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.shares.unread')} />}
          emptyText={<Empty description={t('pipelines.shares.empty')} />}
          columns={columns}
          pagination={false}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(next, nextSize) => {
                setCurrent(next);
                setSize(nextSize);
              }}
            />
          }
        />
      </Space>
      {accepting ? (
        <AcceptShareInviteModal
          onClose={() => setAccepting(false)}
          onDone={() => {
            setAccepting(false);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}
