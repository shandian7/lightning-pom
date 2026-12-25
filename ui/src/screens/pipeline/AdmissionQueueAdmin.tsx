// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Pagination, Select, Space, Tag, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  isFailure,
  listPipelineQueue,
  listPlatformTenants,
  type Page,
  type PipelineQueueItemState,
  type PipelineQueueItemView,
  type PlatformTenantView,
} from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { useReadFailure } from '../../hooks/useReadFailure';
import { t } from '../../i18n/i18n';
import { formatDuration } from '../../utils/time';
import { queueStateKey, statusColor } from './i18n/labels';
import { idCell } from './admissionCells';
import { QueueActionModal } from './AdmissionQueueActionModal';

const QUEUE_STATES: PipelineQueueItemState[] = [
  'WAITING',
  'CLAIMED',
  'ADMITTED',
  'EXPIRED',
  'CANCELLED',
];

export function PipelineQueueAdmin() {
  const onReadFailure = useReport('pipeline-admission-read');
  const onWriteFailure = useReport('pipeline-admission-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineQueueItemView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [tenantId, setTenantId] = useState('');
  const [platformTenants, setPlatformTenants] = useState<PlatformTenantView[]>([]);
  const [state, setState] = useState<PipelineQueueItemState | undefined>();
  const [action, setAction] = useState<{
    item: PipelineQueueItemView;
    action: 'admit' | 'expire';
  } | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineQueue(tenantId.trim() || undefined, state, current, size);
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
  }, [tenantId, state, current, size, onReadFailure, setReadFailure]);

  // The queue spans every tenant, so the filter offers the registry rather than asking for an id: this
  // directory is platform-only, which is what keeps a normal member from enumerating tenants.
  useEffect(() => {
    let alive = true;
    void listPlatformTenants().then((answer) => {
      if (alive && !isFailure(answer) && Array.isArray(answer)) setPlatformTenants(answer);
    });
    return () => {
      alive = false;
    };
  }, []);

  const [loading, setLoading] = useState(true);
  const { refresh } = useLiveRefresh(reload);
  // refresh's identity is stable, so the filters and page have to be named here: they change the request,
  // not the reader.
  useEffect(() => {
    void refresh();
  }, [refresh, tenantId, state, current, size]);

  const columns = useMemo(
    () => [
      {
        // The readable lead - what the entry is about. The queue spans every tenant, so a uuid first tells
        // the operator nothing they can act on.
        title: t('pipelines.admission.object'),
        key: 'object',
        render: (_: unknown, row: PipelineQueueItemView) => (
          <Space orientation="vertical" size={4}>
            <Typography.Text strong>{row.concurrencyKey}</Typography.Text>
            <Tag color={statusColor(row.state)}>{t(queueStateKey(row.state))}</Tag>
          </Space>
        ),
      },
      {
        title: t('pipelines.admission.id'),
        dataIndex: 'id',
        key: 'id',
        width: 130,
        render: (value: string) => <IdentifierText id={value} copyable />,
      },
      {
        title: t('pipelines.admission.tenant'),
        dataIndex: 'tenantId',
        key: 'tenantId',
        width: 160,
        render: (value: string, row: PipelineQueueItemView) => (
          <IdentifierText id={value} label={row.tenantName} copyable />
        ),
      },
      {
        title: t('pipelines.admission.subject'),
        key: 'subject',
        render: (_: unknown, row: PipelineQueueItemView) => (
          <Space orientation="vertical" size={0}>
            <span>{row.subjectType}</span>
            {idCell(row.subjectId)}
          </Space>
        ),
      },
      {
        title: t('pipelines.admission.run'),
        key: 'run',
        render: (_: unknown, row: PipelineQueueItemView) => idCell(row.runId),
      },
      {
        title: t('pipelines.admission.priority'),
        dataIndex: 'priority',
        key: 'priority',
      },
      {
        title: t('pipelines.admission.wait'),
        key: 'wait',
        render: (_: unknown, row: PipelineQueueItemView) => formatDuration(row.waitMillis),
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineQueueItemView) =>
          row.state === 'WAITING' || row.state === 'CLAIMED' ? (
            <Space wrap>
              <Button type="primary" onClick={() => setAction({ item: row, action: 'admit' })}>
                {t('pipelines.admission.admit')}
              </Button>
              <Button danger onClick={() => setAction({ item: row, action: 'expire' })}>
                {t('pipelines.admission.expire')}
              </Button>
            </Space>
          ) : null,
      },
    ],
    [t, statusColor, queueStateKey, idCell, formatDuration, setAction],
  );

  return (
    <Card title={t('pipelines.admission.queueTitle')}>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Select
            allowClear
            showSearch
            value={tenantId || undefined}
            options={platformTenants.map((tenant) => ({
              value: tenant.tenantId,
              label: tenant.displayName,
            }))}
            onChange={(value) => {
              setTenantId(value ?? '');
              setCurrent(1);
            }}
            filterOption={(input, option) =>
              String(option?.label ?? '')
                .toLowerCase()
                .includes(input.trim().toLowerCase())
            }
            placeholder={t('pipelines.admission.tenantFilter')}
            aria-label={t('pipelines.admission.tenantFilter')}
            style={{ width: 280 }}
          />
          <Select
            allowClear
            value={state}
            onChange={(value) => {
              setState(value);
              setCurrent(1);
            }}
            placeholder={t('pipelines.admission.stateFilter')}
            aria-label={t('pipelines.admission.stateFilter')}
            options={QUEUE_STATES.map((value) => ({
              value,
              label: t(queueStateKey(value)),
            }))}
            style={{ width: 180 }}
          />
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        </Space>
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-admission-queue"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.admission.unread')} />}
          emptyText={<Empty description={t('pipelines.admission.empty')} />}
          columns={columns}
          pagination={false}
          scroll={{ x: 1100 }}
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
      {action ? (
        <QueueActionModal
          item={action.item}
          action={action.action}
          onClose={() => setAction(null)}
          onDone={() => {
            setAction(null);
            onWriteFailure(null);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}
