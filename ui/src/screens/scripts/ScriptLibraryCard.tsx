// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { CodeOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import type { Failure, Page, ScriptView } from '../../api/api';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { InlineFailures } from '../../components/InlineFailures';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { Can } from '../../permissions/PermissionProvider';
import { t } from '../../i18n/i18n';
import { BODY_STYLE } from './constants';

/** The script library card: refresh, create, notice, failures and the expandable table. */
export function ScriptLibraryCard(props: {
  scripts: Page<ScriptView> | null;
  loading: boolean;
  lastReadAt: Date | null;
  stale: boolean;
  notice: string | null;
  onDismissNotice: () => void;
  readFailure: Failure | undefined;
  columns: TableProps<ScriptView>['columns'];
  onRefresh: () => void;
  onCreate: () => void;
  onPageChange: (current: number, size: number) => void;
}) {
  const {
    scripts,
    loading,
    lastReadAt,
    stale,
    notice,
    onDismissNotice,
    readFailure,
    columns,
    onRefresh,
    onCreate,
    onPageChange,
  } = props;
  return (
    <Card
      title={
        <Space size={8}>
          <CodeOutlined />
          {t('scripts.title')}
        </Space>
      }
      extra={
        <Space size={8} wrap>
          <ReadStamp lastReadAt={lastReadAt} stale={stale} />
          <Button size="small" icon={<ReloadOutlined />} loading={loading} onClick={onRefresh}>
            {t('common.refresh')}
          </Button>
          <Can button="scripts.create">
            <Button size="small" type="primary" onClick={onCreate}>
              {t('scripts.create')}
            </Button>
          </Can>
        </Space>
      }
    >
      <Flex vertical gap={12}>
        <Typography.Paragraph type="secondary" style={{ marginBottom: 'var(--lp-space-0)' }}>
          {t('scripts.explainer')}
        </Typography.Paragraph>
        {notice !== null ? (
          <Alert type="success" showIcon closable title={notice} onClose={onDismissNotice} />
        ) : null}
        <InlineFailures failures={[readFailure]} onRetry={onRefresh} />
        <ReadableTable
          tableId="scripts-library"
          rowKey="id"
          size="small"
          pagination={false}
          tableLayout="fixed"
          scroll={{ x: 980 }}
          columns={columns}
          loading={loading && scripts === null}
          reading={scripts?.records ?? null}
          unreadText={t('scripts.unread')}
          emptyText={t('scripts.empty')}
          toolbarExtra={<PageBar page={scripts} marginTop={0} onChange={onPageChange} />}
          expandable={{
            expandedRowRender: (script) => (
              <Space orientation="vertical" size={8} style={{ width: '100%' }}>
                <Typography.Text type="secondary">
                  {t(script.kind === 'ARGV' ? 'scripts.argv' : 'scripts.body')}
                </Typography.Text>
                <pre style={BODY_STYLE}>{script.body}</pre>
              </Space>
            ),
          }}
        />
      </Flex>
    </Card>
  );
}
