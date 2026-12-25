// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, InputNumber, Modal, Pagination, Space, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  isFailure,
  listPipelineConcurrencyPolicies,
  updatePipelineConcurrencyPolicy,
  type Page,
  type PipelineConcurrencyPolicyView,
} from '../../api/api';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { escalatedFailure } from '../../components/failurePolicy';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { useReadFailure } from '../../hooks/useReadFailure';
import { t } from '../../i18n/i18n';

function PolicyModal(props: {
  policy: PipelineConcurrencyPolicyView;
  onClose: () => void;
  onDone: () => void;
}) {
  const onWriteFailure = useReport('pipeline-admission-write');
  const [maxActiveRuns, setMaxActiveRuns] = useState(props.policy.maxActiveRuns);
  const [maxActiveStages, setMaxActiveStages] = useState(props.policy.maxActiveStages);
  const [weight, setWeight] = useState(props.policy.weight);
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    if (maxActiveRuns == null || maxActiveStages == null || weight == null) return;
    setBusy(true);
    const answer = await updatePipelineConcurrencyPolicy({
      scope: props.policy.scope,
      scopeKey: props.policy.scopeKey,
      tenantId: props.policy.tenantId,
      maxActiveRuns,
      maxActiveStages,
      weight,
      expectedVersion: props.policy.version,
    });
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    props.onDone();
  };
  return (
    <Modal
      title={`${t('pipelines.admission.edit')} · ${props.policy.scope}/${props.policy.scopeKey}`}
      open
      onOk={() => void submit()}
      onCancel={props.onClose}
      confirmLoading={busy}
    >
      <Space orientation="vertical" size={12} style={{ width: '100%' }}>
        <label htmlFor="policy-max-active-runs">{t('pipelines.admission.maxActiveRuns')}</label>
        <InputNumber
          id="policy-max-active-runs"
          min={1}
          value={maxActiveRuns}
          onChange={(value) => setMaxActiveRuns(value ?? 0)}
          aria-label={t('pipelines.admission.maxActiveRuns')}
          style={{ width: '100%' }}
        />
        <label htmlFor="policy-max-active-stages">{t('pipelines.admission.maxActiveStages')}</label>
        <InputNumber
          id="policy-max-active-stages"
          min={1}
          value={maxActiveStages}
          onChange={(value) => setMaxActiveStages(value ?? 0)}
          aria-label={t('pipelines.admission.maxActiveStages')}
          style={{ width: '100%' }}
        />
        <label htmlFor="policy-weight">{t('pipelines.admission.weight')}</label>
        <InputNumber
          id="policy-weight"
          min={1}
          max={100}
          value={weight}
          onChange={(value) => setWeight(value ?? 0)}
          aria-label={t('pipelines.admission.weight')}
          style={{ width: '100%' }}
        />
      </Space>
    </Modal>
  );
}

export function PipelineLimitsAdmin() {
  const onReadFailure = useReport('pipeline-admission-read');
  const [readFailure, setReadFailure] = useReadFailure();
  const [page, setPage] = useState<Page<PipelineConcurrencyPolicyView> | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);
  const [editing, setEditing] = useState<PipelineConcurrencyPolicyView | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineConcurrencyPolicies(current, size);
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
  }, [current, size, onReadFailure, setReadFailure]);

  const { refresh } = useLiveRefresh(reload);
  useEffect(() => {
    void refresh();
  }, [refresh, current, size]);

  const columns = useMemo(
    () => [
      {
        title: t('pipelines.admission.scope'),
        dataIndex: 'scope',
        key: 'scope',
        render: (scope: string) => <EnumTag domain="admissionScope" value={scope} />,
      },
      {
        title: t('pipelines.admission.scopeKey'),
        dataIndex: 'scopeKey',
        key: 'scopeKey',
        render: (value: string) => <Typography.Text code>{value}</Typography.Text>,
      },
      {
        // A policy may be global, so this tenant is often absent; when it is present the id stands alone as a
        // handle rather than being wrapped in a name this view does not carry.
        title: t('pipelines.admission.tenant'),
        dataIndex: 'tenantId',
        key: 'tenantId',
        width: 160,
        render: (value: string | null) => (
          <>{value === null ? '—' : <IdentifierText id={value} copyable />}</>
        ),
      },
      {
        title: t('pipelines.admission.maxActiveRuns'),
        dataIndex: 'maxActiveRuns',
        key: 'maxActiveRuns',
      },
      {
        title: t('pipelines.admission.maxActiveStages'),
        dataIndex: 'maxActiveStages',
        key: 'maxActiveStages',
      },
      {
        title: t('pipelines.admission.weight'),
        dataIndex: 'weight',
        key: 'weight',
      },
      {
        title: t('pipelines.admission.version'),
        dataIndex: 'version',
        key: 'version',
      },
      {
        title: t('common.actions'),
        key: 'actions',
        render: (_: unknown, row: PipelineConcurrencyPolicyView) => (
          <Button onClick={() => setEditing(row)}>{t('pipelines.admission.edit')}</Button>
        ),
      },
    ],
    [t, setEditing],
  );

  return (
    <Card title={t('pipelines.admission.limitsTitle')}>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
        <InlineFailures failures={[readFailure]} onRetry={() => void refresh()} />
        <ReadableTable
          tableId="pipeline-admission-policies"
          rowKey={(row) => `${row.scope}:${row.tenantId}:${row.scopeKey}`}
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.admission.unread')} />}
          emptyText={<Empty description={t('pipelines.admission.empty')} />}
          columns={columns}
          pagination={false}
          scroll={{ x: 900 }}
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
      {editing ? (
        <PolicyModal
          policy={editing}
          onClose={() => setEditing(null)}
          onDone={() => {
            setEditing(null);
            void refresh();
          }}
        />
      ) : null}
    </Card>
  );
}
