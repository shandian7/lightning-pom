// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ClockCircleOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Popconfirm, Space, Typography } from 'antd';
import { IdentifierText } from '../../components/IdentifierText';
import { ReadableTable } from '../../components/ReadableTable';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  evictSession,
  isFailure,
  listSessions,
  type OperatorSession,
  type Page,
} from '../../api/api';
import { when } from '../../utils/time';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { PageBar } from '../../components/PageBar';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The online sessions of the tenant the console stands in, and the one route that ends somebody else's.
 * The read is OWNER-only on the control plane and the card does not hide itself by role: another role is
 * answered 403 with its machine code, which is the same honesty the members card keeps.
 *
 * The list is read, not pushed: `lastSeenAt` is the freshness the operator sees, and refreshing is a click.
 */
export function SessionsCard() {
  const onReadFailure = useReport('org-sessions');
  const onWrite = useReport('org-session-write');
  const [sessions, setSessions] = useState<Page<OperatorSession> | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(true);
  const [evicting, setEvicting] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listSessions(pageNo, pageSize);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setSessions(answer);
      setReadFailure(null);
      onReadFailure(null);
    }
    setLoading(false);
  }, [onReadFailure, pageNo, pageSize, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const onEvict = useCallback(
    async (row: OperatorSession) => {
      setEvicting(row.id);
      const answer = await evictSession(row.id);
      setEvicting(null);
      if (answer !== true) {
        onWrite(answer);
        return;
      }
      onWrite(null);
      setNotice(t('org.sessions.evicted'));
      void reload();
    },
    [onWrite, reload],
  );

  const columns: TableProps<OperatorSession>['columns'] = useMemo(
    () => [
      { title: t('org.members.loginName'), dataIndex: 'loginName', key: 'loginName' },
      { title: t('org.members.displayName'), dataIndex: 'displayName', key: 'displayName' },
      {
        title: t('org.members.id'),
        dataIndex: 'id',
        key: 'id',
        width: 180,
        render: (value: string) => <IdentifierText id={value} copyable />,
      },
      {
        title: t('org.sessions.createdAt'),
        dataIndex: 'createdAtEpochMillis',
        key: 'createdAt',
        render: when,
      },
      {
        title: t('org.sessions.lastSeenAt'),
        dataIndex: 'lastSeenAtEpochMillis',
        key: 'lastSeenAt',
        render: when,
      },
      {
        title: t('common.actions'),
        key: 'actions',
        width: 120,
        render: (_: unknown, row: OperatorSession) => (
          <Popconfirm
            title={t('org.sessions.evictConfirmTitle')}
            description={t('org.sessions.evictConfirmBody')}
            okText={t('org.sessions.evictOk')}
            cancelText={t('common.rethink')}
            onConfirm={() => void onEvict(row)}
          >
            <Button size="small" danger loading={evicting === row.id}>
              {t('org.sessions.evict')}
            </Button>
          </Popconfirm>
        ),
      },
    ],
    [t, when, onEvict, evicting],
  );

  return (
    <Card
      title={
        <Space size={8}>
          <ClockCircleOutlined />
          {t('org.sessions.title')}
        </Space>
      }
      extra={
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void reload()}
        >
          {t('common.refresh')}
        </Button>
      }
    >
      <Flex vertical gap={12}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {t('org.sessions.explainer')}
        </Typography.Paragraph>
        {notice !== null ? (
          <Alert type="success" showIcon closable title={notice} onClose={() => setNotice(null)} />
        ) : null}
        <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
        <ReadableTable
          tableId="org-sessions"
          rowKey="id"
          className="lp-tenant-table"
          size="small"
          pagination={false}
          loading={loading}
          scroll={{ x: 760 }}
          columns={columns}
          reading={sessions?.records ?? null}
          unreadText={t('org.sessions.unread')}
          emptyText={t('org.sessions.empty')}
          toolbarExtra={
            <PageBar
              page={sessions}
              marginTop={0}
              onChange={(current, size) => {
                setPageNo(current);
                setPageSize(size);
              }}
            />
          }
        />
      </Flex>
    </Card>
  );
}
