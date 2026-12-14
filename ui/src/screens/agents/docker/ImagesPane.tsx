import { ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Form, Input, Popconfirm, Progress, Select, Space, Typography } from 'antd';
import { ReadableTable } from '../../../components/ReadableTable';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  isFailure,
  listImages,
  listRegistries,
  pullImage,
  readPull,
  removeImage,
  type Agent,
  type ImageView,
  type PullView,
  type RegistryView,
} from '../../../api/api';
import type { Reporter } from '../../../components/FailureAlert';
import { InlineFailures } from '../../../components/InlineFailures';
import { escalatedFailure } from '../../../components/failurePolicy';
import { TruncationNotice } from '../../../components/TruncationNotice';
import { Can } from '../../../permissions/PermissionProvider';
import { t, type MessageKey } from '../../../i18n/i18n';
import { whenDate } from '../../../utils/time';
import { useReadFailure } from '../../../hooks/useReadFailure';

/** Megabyte-scale sizes read better as units than as thirteen digits; the engine reports bytes. */
function humanSize(bytes: number): string {
  if (bytes >= 1024 * 1024 * 1024) {
    return `${(bytes / (1024 * 1024 * 1024)).toFixed(1)} GB`;
  }
  if (bytes >= 1024 * 1024) {
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }
  if (bytes >= 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }
  return `${bytes} B`;
}

/** Exported so the choice can be asked without rendering the pane, like the other state-to-sentence maps. */
export function pullStateKey(state: PullView['state']): MessageKey {
  switch (state) {
    case 'RUNNING':
      return 'docker.pull.running';
    case 'SUCCEEDED':
      return 'docker.pull.succeeded';
    case 'FAILED':
      return 'docker.pull.failed';
  }
}

/**
 * The machine's images, the one delete and the one pull. The pull is a 202 and a poll: the request returns
 * before the download starts meaningfully, and the progress lives on the `pullId` view, so this pane holds
 * one poll in flight and shows the row it is watching until the state leaves RUNNING. A registry host is a
 * pick from the tenant's own rows, never free text - the backend refuses a host it cannot find, and the
 * console saying so up front is cheaper than a 404 after a minute of downloading.
 */
export function ImagesPane(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  // The reporter is a fresh closure each render; the ref keeps the read callback from looping on it.
  const readReporter = useRef(props.report('docker.images'));
  readReporter.current = props.report('docker.images');
  // Pulls, deletes and the pull watch are operations; their refusals keep going to the shell.
  const onWriteFailure = props.report('docker.images-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [rows, setRows] = useState<ImageView[] | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [truncated, setTruncated] = useState(false);
  const [busy, setBusy] = useState(false);
  const [pulling, setPulling] = useState<PullView | null>(null);
  const [registries, setRegistries] = useState<RegistryView[]>([]);
  const [form] = Form.useForm<{ image: string; registryHost?: string }>();
  const pollRef = useRef<number | null>(null);
  const readingRef = useRef(false);

  const reload = useCallback(async () => {
    const answer = await listImages(agent.id);
    setLoaded(true);
    if (isFailure(answer)) {
      setReadFailure(answer);
      readReporter.current(escalatedFailure([answer]));
      return false;
    }
    readReporter.current(null);
    setReadFailure(null);
    setRows(answer.rows);
    setTruncated(answer.truncated);
    return true;
  }, [agent.id, setReadFailure]);

  const reloadRegistries = useCallback(async () => {
    const answer = await listRegistries(1, 200);
    if (isFailure(answer)) {
      // A read the pull pane can live without: the select just stays empty and pull stays anonymous.
      setRegistries([]);
      return;
    }
    setRegistries(answer.records);
  }, []);

  useEffect(() => {
    setRows(null);
    setLoaded(false);
    void reload();
    void reloadRegistries();
  }, [reload, reloadRegistries]);

  // One poll at a time, cleared on unmount: a pull view outliving the pane would keep asking a machine the
  // operator has already navigated away from.
  useEffect(() => {
    return () => {
      // Keyed by the machine: switching agents tears the old poll down instead of letting it keep asking
      // a machine the operator has already left.
      if (pollRef.current !== null) {
        window.clearInterval(pollRef.current);
      }
      readingRef.current = false;
    };
  }, [agent.id]);

  const watch = useCallback(
    (pullId: string) => {
      if (pollRef.current !== null) {
        window.clearInterval(pollRef.current);
      }
      pollRef.current = window.setInterval(() => {
        if (readingRef.current || document.visibilityState !== 'visible') {
          return;
        }
        readingRef.current = true;
        void (async () => {
          try {
            const answer = await readPull(agent.id, pullId);
            if (isFailure(answer)) {
              window.clearInterval(pollRef.current ?? undefined);
              pollRef.current = null;
              setPulling(null);
              onWriteFailure(answer);
              return;
            }
            onWriteFailure(null);
            setPulling(answer);
            if (answer.state !== 'RUNNING') {
              window.clearInterval(pollRef.current ?? undefined);
              pollRef.current = null;
              void reload();
            }
          } finally {
            readingRef.current = false;
          }
        })();
      }, 1000);
    },
    [agent.id, onWriteFailure, reload],
  );

  const onPull = useCallback(
    async (values: { image: string; registryHost?: string }) => {
      setBusy(true);
      const answer = await pullImage(agent.id, values.image.trim(), values.registryHost);
      setBusy(false);
      if (isFailure(answer)) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      watch(answer.pullId);
    },
    [agent.id, onWriteFailure, watch],
  );

  const onRemove = useCallback(
    async (image: string) => {
      setBusy(true);
      const answer = await removeImage(agent.id, image, false);
      setBusy(false);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      void reload();
    },
    [agent.id, onWriteFailure, reload],
  );

  const columns: TableProps<ImageView>['columns'] = useMemo(
    () => [
      {
        title: t('docker.images.tags'),
        dataIndex: 'repoTags',
        ellipsis: true,
        render: (tags: string[], row: ImageView) => (
          <Space size={4}>
            <Typography.Text strong>{tags[0] ?? `<${row.id.slice(0, 12)}>`}</Typography.Text>
            {tags.length > 1 ? (
              <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                +{tags.length - 1}
              </Typography.Text>
            ) : null}
          </Space>
        ),
      },
      {
        title: t('docker.images.size'),
        dataIndex: 'sizeBytes',
        width: 110,
        render: (bytes: number) => humanSize(bytes),
      },
      {
        title: t('docker.images.created'),
        dataIndex: 'createdEpochSeconds',
        width: 130,
        render: (seconds: number) => whenDate(seconds * 1000),
      },
      {
        title: t('docker.containers.actions'),
        key: 'actions',
        width: 100,
        render: (_: unknown, row: ImageView) => {
          const name = row.repoTags[0] ?? row.id;
          return (
            <Can action="MANAGE_DOCKER">
              <Popconfirm
                title={t('docker.removeConfirmTitle')}
                description={t('docker.images.removeConfirmBody')}
                okText={t('docker.confirmOk')}
                cancelText={t('common.rethink')}
                okButtonProps={{ danger: true }}
                onConfirm={() => void onRemove(name)}
              >
                <Button size="small" danger disabled={busy}>
                  {t('docker.action.remove')}
                </Button>
              </Popconfirm>
            </Can>
          );
        },
      },
    ],
    [t, humanSize, whenDate, onRemove, busy],
  );

  const progress =
    pulling !== null && pulling.total !== null && pulling.total > 0
      ? Math.round(((pulling.current ?? 0) / pulling.total) * 100)
      : undefined;

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Form form={form} layout="inline" onFinish={onPull}>
        <Form.Item
          name="image"
          rules={[{ required: true, message: t('docker.images.needImage') }]}
          style={{ minWidth: 260 }}
        >
          <Input placeholder={t('docker.images.imagePlaceholder')} />
        </Form.Item>
        <Form.Item name="registryHost">
          <Select
            allowClear
            placeholder={t('docker.images.registryPlaceholder')}
            style={{ minWidth: 180 }}
            options={registries.map((row) => ({ value: row.host, label: row.host }))}
          />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={busy}>
            {t('docker.images.pull')}
          </Button>
        </Form.Item>
      </Form>
      {pulling !== null ? (
        <Alert
          type={
            pulling.state === 'RUNNING'
              ? 'info'
              : pulling.state === 'SUCCEEDED'
                ? 'success'
                : 'error'
          }
          showIcon
          closable
          onClose={() => setPulling(null)}
          title={`${pulling.image} — ${t(pullStateKey(pulling.state))}`}
          description={
            <Space orientation="vertical" size={4} style={{ width: '100%' }}>
              {progress !== undefined ? <Progress percent={progress} size="small" /> : null}
              <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                {pulling.status}
                {pulling.reason !== null ? ` — ${pulling.reason}` : ''}
              </Typography.Text>
            </Space>
          }
        />
      ) : null}
      <Space size={8}>
        <Button size="small" icon={<ReloadOutlined />} onClick={() => void reload()}>
          {t('common.refresh')}
        </Button>
        <TruncationNotice truncated={truncated} shown={rows?.length} />
      </Space>
      <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
      <ReadableTable
        tableId="docker-images"
        rowKey="id"
        size="small"
        pagination={false}
        loading={!loaded}
        columns={columns}
        reading={rows ?? null}
        scroll={{ x: 640 }}
        emptyText={t('docker.images.empty')}
      />
    </Space>
  );
}
