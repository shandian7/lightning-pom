// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Pagination, Space, Typography } from 'antd';
import { useMemo } from 'react';
import { InlineFailures } from '../../components/InlineFailures';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { ChainEditorModal } from './ChainEditorModal';
import { ChainRecentEvents } from './ChainRecentEvents';
import { chainColumns } from './chainColumns';
import { usePipelineChains } from './usePipelineChains';

export function PipelineChains(props: { definitionId: string }) {
  const chain = usePipelineChains(props.definitionId);
  const {
    readFailures,
    page,
    current,
    size,
    setCurrent,
    setSize,
    loading,
    busy,
    reload,
    open,
    toggle,
    remove,
    definitionName,
    grantFor,
    grantState,
  } = chain;

  const columns = useMemo(
    () =>
      chainColumns({
        definitionName,
        grantFor,
        grantState,
        busy,
        toggle,
        open,
        remove,
      }),
    [definitionName, grantFor, grantState, busy, toggle, open, remove],
  );

  return (
    <Card
      title={t('pipelines.chains.title')}
      extra={
        <Space>
          <Can action="MANAGE_PIPELINE_CHAINS">
            <Button
              type="primary"
              icon={<PlusOutlined />}
              aria-label={t('pipelines.chains.create')}
              onClick={() => open('new')}
            >
              {t('pipelines.chains.create')}
            </Button>
          </Can>
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void reload()} />
        </Space>
      }
    >
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('pipelines.chains.description')}</Typography.Text>
        <InlineFailures
          failures={[readFailures.chains, readFailures.definitions, readFailures.grants]}
          onRetry={() => void reload()}
        />
        <ReadableTable
          tableId="pipeline-chains"
          rowKey="id"
          loading={loading}
          reading={page?.records ?? null}
          unreadText={<Empty description={t('pipelines.chains.unread')} />}
          emptyText={<Empty description={t('pipelines.chains.empty')} />}
          columns={columns}
          pagination={false}
          toolbarExtra={
            <Pagination
              current={current}
              pageSize={size}
              total={page?.total ?? 0}
              showSizeChanger
              onChange={(nextCurrent, nextSize) => {
                setCurrent(nextCurrent);
                setSize(nextSize);
              }}
            />
          }
          expandable={{
            expandedRowRender: (row) => <ChainRecentEvents chainId={row.id} />,
          }}
        />
      </Space>
      <ChainEditorModal chain={chain} />
    </Card>
  );
}
