import { ReadableTable } from '../../../components/ReadableTable';
import { ReloadOutlined } from '@ant-design/icons';
import { Button, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  containerAction,
  isFailure,
  listContainers,
  type Agent,
  type ContainerAction,
  type ContainerView,
} from '../../../api/api';
import { EnumTag } from '../../../components/EnumTag';
import type { Reporter } from '../../../components/FailureAlert';
import { InlineFailures } from '../../../components/InlineFailures';
import { escalatedFailure } from '../../../components/failurePolicy';
import { TruncationNotice } from '../../../components/TruncationNotice';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { useReadFailure } from '../../../hooks/useReadFailure';

/**
 * The machine's containers and the lifecycle writes. The six actions are the backend's six verbs with no
 * client-side reinvention: each answers 204 and the list reloads, because the row the operator just acted on
 * may have changed shape (a stopped container reads differently than a running one). Every disruptive action
 * asks first - stop, restart and pause interrupt whatever the container is serving, and remove is not
 * "try again" at all - and `force` stays off unless the operator asks for it, since force is what removes a
 * container the engine still holds a reference to.
 */
export function ContainersPane(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  // The reporter is a fresh closure each render; the ref keeps the read callback from looping on it.
  const readReporter = useRef(props.report('docker.containers'));
  readReporter.current = props.report('docker.containers');
  // A lifecycle write's refusal stays with the shell, not beside the list it was asked to change.
  const onWriteFailure = props.report('docker.containers-write');
  const [readFailure, setReadFailure] = useReadFailure();
  const [rows, setRows] = useState<ContainerView[] | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [truncated, setTruncated] = useState(false);
  const [busyId, setBusyId] = useState<string | null>(null);

  // A read started for the previous machine must not land on the new one's table.
  const seqRef = useRef(0);

  const reload = useCallback(async () => {
    const seq = ++seqRef.current;
    const answer = await listContainers(agent.id);
    if (seq !== seqRef.current) {
      return false;
    }
    // A refused read is still an answer: without this flag the table would spin forever, because its
    // loading condition is "nothing has been read" and a refusal never puts rows on screen.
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

  useEffect(() => {
    setRows(null);
    setLoaded(false);
    void reload();
  }, [reload]);

  const onAction = useCallback(
    async (containerId: string, action: ContainerAction, force: boolean) => {
      setBusyId(containerId);
      const answer = await containerAction(agent.id, containerId, action, force);
      setBusyId(null);
      if (answer !== true) {
        onWriteFailure(answer);
        return;
      }
      onWriteFailure(null);
      void reload();
    },
    [agent.id, onWriteFailure, reload],
  );

  const columns: TableProps<ContainerView>['columns'] = useMemo(
    () => [
      {
        title: t('docker.containers.name'),
        dataIndex: 'name',
        ellipsis: true,
        render: (name: string, row: ContainerView) => (
          <Space size={4}>
            <Typography.Text strong>{name}</Typography.Text>
            <Typography.Text
              code
              copyable={{ text: row.id }}
              style={{ fontSize: 'var(--lp-font-xs)' }}
            >
              {row.id.slice(0, 12)}
            </Typography.Text>
          </Space>
        ),
      },
      { title: t('docker.containers.image'), dataIndex: 'image', ellipsis: true },
      {
        title: t('docker.containers.state'),
        dataIndex: 'state',
        width: 110,
        render: (state: string, row: ContainerView) => (
          <EnumTag
            domain="containerState"
            value={state}
            color={state === 'running' ? 'green' : row.state === 'paused' ? 'orange' : 'default'}
          />
        ),
      },
      // ux-allow UX005: docker container status is a human-readable engine summary, not an enum
      { title: t('docker.containers.status'), dataIndex: 'status', ellipsis: true },
      {
        title: t('docker.containers.actions'),
        key: 'actions',
        width: 320,
        render: (_: unknown, row: ContainerView) => {
          const running = row.state === 'running';
          return (
            <Space size={4} wrap>
              {running ? (
                <>
                  <Can action="MANAGE_DOCKER">
                    <Popconfirm
                      title={t('docker.stopConfirmTitle')}
                      description={t('docker.stopConfirmBody')}
                      okText={t('docker.confirmOk')}
                      cancelText={t('common.rethink')}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => void onAction(row.id, 'stop', false)}
                    >
                      <Button size="small" disabled={busyId !== null}>
                        {t('docker.action.stop')}
                      </Button>
                    </Popconfirm>
                  </Can>
                  <Can action="MANAGE_DOCKER">
                    <Popconfirm
                      title={t('docker.restartConfirmTitle')}
                      description={t('docker.restartConfirmBody')}
                      okText={t('docker.confirmOk')}
                      cancelText={t('common.rethink')}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => void onAction(row.id, 'restart', false)}
                    >
                      <Button size="small" disabled={busyId !== null}>
                        {t('docker.action.restart')}
                      </Button>
                    </Popconfirm>
                  </Can>
                  <Can action="MANAGE_DOCKER">
                    <Popconfirm
                      title={t('docker.pauseConfirmTitle')}
                      description={t('docker.pauseConfirmBody')}
                      okText={t('docker.confirmOk')}
                      cancelText={t('common.rethink')}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => void onAction(row.id, 'pause', false)}
                    >
                      <Button size="small" disabled={busyId !== null}>
                        {t('docker.action.pause')}
                      </Button>
                    </Popconfirm>
                  </Can>
                </>
              ) : (
                <>
                  <Can action="MANAGE_DOCKER">
                    <Button
                      size="small"
                      disabled={busyId !== null}
                      onClick={() => void onAction(row.id, 'start', false)}
                    >
                      {t('docker.action.start')}
                    </Button>
                  </Can>
                  {row.state === 'paused' ? (
                    <Can action="MANAGE_DOCKER">
                      <Button
                        size="small"
                        disabled={busyId !== null}
                        onClick={() => void onAction(row.id, 'unpause', false)}
                      >
                        {t('docker.action.unpause')}
                      </Button>
                    </Can>
                  ) : null}
                </>
              )}
              <Can action="MANAGE_DOCKER">
                <Popconfirm
                  title={t('docker.removeConfirmTitle')}
                  description={t('docker.removeConfirmBody')}
                  okText={t('docker.confirmOk')}
                  cancelText={t('common.rethink')}
                  okButtonProps={{ danger: true }}
                  onConfirm={() => void onAction(row.id, 'remove', false)}
                >
                  <Button size="small" danger disabled={busyId !== null}>
                    {t('docker.action.remove')}
                  </Button>
                </Popconfirm>
              </Can>
            </Space>
          );
        },
      },
    ],
    [t, onAction, busyId],
  );

  return (
    <Space orientation="vertical" size={12} style={{ width: '100%' }}>
      <Space size={8}>
        <Button size="small" icon={<ReloadOutlined />} onClick={() => void reload()}>
          {t('common.refresh')}
        </Button>
        <TruncationNotice truncated={truncated} shown={rows?.length} />
      </Space>
      <InlineFailures failures={[readFailure]} onRetry={() => void reload()} />
      <ReadableTable
        tableId="docker-containers"
        rowKey="id"
        size="small"
        pagination={false}
        loading={!loaded}
        columns={columns}
        reading={rows ?? null}
        scroll={{ x: 700 }}
        emptyText={t('docker.containers.empty')}
      />
    </Space>
  );
}
