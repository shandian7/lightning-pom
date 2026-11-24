import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  isFailure,
  listScriptRuns,
  type Page,
  type ScriptRunRow,
  type ScriptRunStatus,
  type ScriptView,
} from '../../api/api';
import { when } from '../../utils/time';
import type { Reporter } from '../../components/FailureAlert';
import { PageBar } from '../../components/PageBar';
import { ReadableTable } from '../../components/ReadableTable';
import { t } from '../../i18n/i18n';
import { ReadStamp, useLiveRefresh } from '../../hooks/useLiveRefresh';
import { STATUS_COLOR } from './constants';

/**
 * One script's history, newest first. The run row is written after the dispatch returns, so a run still
 * in flight is absent by construction - the panel says so instead of letting an empty table read as
 * "never ran". The command id is the handle the existing abort route understands.
 */
export function ScriptHistory(props: { script: ScriptView; report: Reporter }) {
  const onFailure = props.report('script-history');
  const [rowPage, setRowPage] = useState<Page<ScriptRunRow> | null>(null);
  const rows = rowPage?.records ?? null;
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  const [loading, setLoading] = useState(true);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listScriptRuns(props.script.id, pageNo, pageSize);
    if (isFailure(answer)) {
      onFailure(answer);
      setLoading(false);
      return false;
    }
    onFailure(null);
    setRowPage(answer);
    setLoading(false);
    return true;
  }, [onFailure, props.script.id, pageNo, pageSize]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    subject: `${props.script.id}:${pageNo}:${pageSize}`,
  });

  const columns: TableProps<ScriptRunRow>['columns'] = [
    {
      title: t('common.status'),
      dataIndex: 'status',
      key: 'status',
      width: 120,
      render: (value: ScriptRunStatus) => <Tag color={STATUS_COLOR[value]}>{value}</Tag>,
    },
    {
      title: t('result.exitCode'),
      dataIndex: 'exitCode',
      key: 'exitCode',
      width: 90,
      render: (value: number | null) => (value === null ? '—' : value),
    },
    {
      title: t('scripts.history.actor'),
      dataIndex: 'actor',
      key: 'actor',
      width: 180,
    },
    {
      title: t('scripts.history.startedAt'),
      dataIndex: 'startedAtEpochMillis',
      key: 'startedAt',
      width: 180,
      render: when,
    },
    {
      title: t('common.commandId'),
      dataIndex: 'commandId',
      key: 'commandId',
      render: (value: string) => (
        <Typography.Text code copyable={{ text: value }}>
          {value}
        </Typography.Text>
      ),
    },
  ];

  return (
    <Card
      title={t('scripts.history.title', { name: props.script.name })}
      extra={
        <Space size={8}>
          <ReadStamp lastReadAt={lastReadAt} stale={stale} />
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void refresh()}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <Flex vertical gap={12}>
        <Alert type="info" showIcon title={t('scripts.history.caveat')} />
        <ReadableTable
          rowKey="id"
          size="small"
          pagination={false}
          columns={columns}
          loading={loading && rows === null}
          reading={rows}
          unreadText={t('scripts.history.unread')}
          emptyText={t('scripts.history.empty')}
          scroll={{ x: 760 }}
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
        />
      </Flex>
    </Card>
  );
}
