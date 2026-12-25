// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ApartmentOutlined, ReloadOutlined } from '@ant-design/icons';
import { useCallback, useMemo } from 'react';
import { Button, Card, Flex, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { ReadableTable } from '../../components/ReadableTable';
import { PageBar } from '../../components/PageBar';
import { usePagedRead } from '../../hooks/usePagedRead';
import { useReport } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { listOwnTenants, type Failure, type TenantOption } from '../../api/api';
import { t } from '../../i18n/i18n';
import { tenantDisplayName } from '../../components/tenantName';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The tenant's own reference row: which tenants this account can stand in, their ids and its roles. The
 * switch itself lives in the rail's global tenant control; this card is what an operator reads when they
 * need an id or want to confirm the roles they hold here, so it has no competing switch button.
 */
export function TenantsCard() {
  const onReadFailure = useReport('org-tenants');
  const [readFailure, setReadFailure] = useReadFailure();
  const handleFailure = useCallback(
    (failure: Failure | null) => {
      setReadFailure(failure);
      onReadFailure(escalatedFailure([failure]));
    },
    [onReadFailure, setReadFailure],
  );
  const {
    page: tenants,
    setPageNo,
    setPageSize,
    loading,
    reload,
  } = usePagedRead<TenantOption>({
    fetch: listOwnTenants,
    onFailure: handleFailure,
  });

  const columns: TableProps<TenantOption>['columns'] = useMemo(
    () => [
      {
        title: t('common.name'),
        dataIndex: 'displayName',
        key: 'displayName',
        render: (_value: string | null, row) => (
          <Space size={6} wrap>
            {tenantDisplayName(row, t)}
            {row.current ? <Tag color="blue">{t('org.tenant.current')}</Tag> : null}
            {row.status === 'SUSPENDED' ? <Tag color="red">{t('org.tenant.suspended')}</Tag> : null}
          </Space>
        ),
      },
      {
        title: t('org.tenant.id'),
        dataIndex: 'tenant',
        key: 'tenant',
        render: (value: string) => (
          <Typography.Text code copyable={{ text: value }}>
            {value}
          </Typography.Text>
        ),
      },
      {
        title: t('org.roles'),
        dataIndex: 'roles',
        key: 'roles',
        render: (value: string[]) => (
          <Space size={4} wrap>
            {value.map((role) => (
              <Tag key={role} variant="filled">
                {role}
              </Tag>
            ))}
          </Space>
        ),
      },
    ],
    [t, tenantDisplayName],
  );

  return (
    <Card
      title={
        <Space size={8}>
          <ApartmentOutlined />
          {t('org.tenant.title')}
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
          {t('org.tenant.explainer')}
        </Typography.Paragraph>
        <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
        <ReadableTable
          tableId="org-tenants"
          rowKey="tenant"
          className="lp-tenant-table"
          size="small"
          pagination={false}
          loading={loading}
          columns={columns}
          reading={tenants?.records ?? null}
          unreadText={t('org.tenant.unread')}
          emptyText={t('org.tenant.noTenants')}
          toolbarExtra={
            <PageBar
              page={tenants}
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
