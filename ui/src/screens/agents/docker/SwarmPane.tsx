import { EditOutlined, FileTextOutlined, PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Space, Tag, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import type { Agent } from '../../../api/api';
import {
  isFailure,
  listSwarmNodes,
  listSwarmServices,
  listSwarmTasks,
  type Failure,
  type SwarmNodeView,
  type SwarmServiceView,
  type SwarmTaskView,
} from '../../../api/api';
import { EnumTag } from '../../../components/EnumTag';
import type { Reporter } from '../../../components/FailureAlert';
import { IdentifierText } from '../../../components/IdentifierText';
import { ReadableTable } from '../../../components/ReadableTable';
import { InlineFailures } from '../../../components/InlineFailures';
import { escalatedFailure } from '../../../components/failurePolicy';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { NodeActions } from './SwarmNodeDialogs';
import { NodeEditDialog } from './SwarmNodeDialogs';
import { NodeRemoveDialog } from './SwarmNodeDialogs';
import { ServiceEditor } from './SwarmServiceEditor';
import { RemoveServiceDialog } from './SwarmServiceDialogs';
import { ImageDialog } from './SwarmServiceDialogs';
import { ClusterDialog } from './SwarmClusterDialog';
import { SwarmLogsDrawer } from './SwarmLogsDrawer';

export function SwarmPane(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  // The reporter is a fresh closure each render; the ref keeps the read callback from looping on it.
  const readReporter = useRef(props.report('docker.swarm'));
  readReporter.current = props.report('docker.swarm');
  const [readFailures, setReadFailures] = useState<{
    nodes?: Failure;
    services?: Failure;
    tasks?: Failure;
  }>({});
  const readFailuresRef = useRef<{
    nodes?: Failure;
    services?: Failure;
    tasks?: Failure;
  }>({});
  const [nodes, setNodes] = useState<SwarmNodeView[] | null>(null);
  const [services, setServices] = useState<SwarmServiceView[] | null>(null);
  const [tasks, setTasks] = useState<SwarmTaskView[] | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [editor, setEditor] = useState<{ open: boolean; editing: SwarmServiceView | null }>({
    open: false,
    editing: null,
  });
  const [removing, setRemoving] = useState<SwarmServiceView | null>(null);
  const [imageFor, setImageFor] = useState<SwarmServiceView | null>(null);
  const [nodeEdit, setNodeEdit] = useState<SwarmNodeView | null>(null);
  const [nodeRemove, setNodeRemove] = useState<SwarmNodeView | null>(null);
  const [cluster, setCluster] = useState<'init' | 'join' | 'leave' | null>(null);
  const [logsFor, setLogsFor] = useState<{
    kind: 'service' | 'task';
    id: string;
    label: string;
  } | null>(null);

  // Three reads, one answer: a refused swarm read settles the tables rather than leaving them spinning.
  // Each list keeps whatever it did read - one refused route does not blank the other two.
  const seqRef = useRef(0);

  const reload = useCallback(async () => {
    const seq = ++seqRef.current;
    const [nodeAnswer, serviceAnswer, taskAnswer] = await Promise.all([
      listSwarmNodes(agent.id),
      listSwarmServices(agent.id),
      listSwarmTasks(agent.id),
    ]);
    if (seq !== seqRef.current) {
      return;
    }
    setLoaded(true);
    const next: { nodes?: Failure; services?: Failure; tasks?: Failure } = {};
    if (isFailure(nodeAnswer)) {
      next.nodes = nodeAnswer;
    } else {
      setNodes(nodeAnswer.rows);
    }
    if (isFailure(serviceAnswer)) {
      next.services = serviceAnswer;
    } else {
      setServices(serviceAnswer.rows);
    }
    if (isFailure(taskAnswer)) {
      next.tasks = taskAnswer;
    } else {
      setTasks(taskAnswer.rows);
    }
    readFailuresRef.current = next;
    setReadFailures(next);
    readReporter.current(escalatedFailure(Object.values(next)));
  }, [agent.id]);

  useEffect(() => {
    setLoaded(false);
    void reload();
  }, [reload]);

  const nodeColumns: TableProps<SwarmNodeView>['columns'] = [
    { title: t('docker.swarm.column.name'), dataIndex: 'name', ellipsis: true },
    { title: t('docker.swarm.column.address'), dataIndex: 'address', width: 180, ellipsis: true },
    {
      title: t('docker.swarm.column.state'),
      dataIndex: 'state',
      width: 120,
      render: (state: string) => <EnumTag domain="swarmNodeState" value={state} />,
    },
    {
      title: t('docker.swarm.column.role'),
      dataIndex: 'role',
      width: 120,
      render: (role: string) => <EnumTag domain="swarmRole" value={role} />,
    },
    {
      title: t('docker.swarm.column.availability'),
      dataIndex: 'availability',
      width: 140,
      render: (availability: string) => (
        <Tag color={availability === 'DRAIN' ? 'warning' : 'default'}>{availability}</Tag>
      ),
    },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 190,
      render: (_: unknown, row: SwarmNodeView) => (
        <NodeActions node={row} onEdit={setNodeEdit} onRemove={setNodeRemove} />
      ),
    },
  ];

  const serviceColumns: TableProps<SwarmServiceView>['columns'] = [
    { title: t('docker.swarm.column.name'), dataIndex: 'name', ellipsis: true },
    { title: t('docker.swarm.column.image'), dataIndex: 'image', ellipsis: true },
    { title: t('docker.swarm.column.mode'), dataIndex: 'mode', width: 130 },
    { title: t('docker.swarm.column.replicas'), dataIndex: 'replicas', width: 100 },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 330,
      render: (_: unknown, row: SwarmServiceView) => {
        const editable = row.spec !== null && row.version !== null;
        return (
          <Space size={4}>
            <Button
              size="small"
              icon={<FileTextOutlined />}
              onClick={() => setLogsFor({ kind: 'service', id: row.id, label: row.name })}
            >
              {t('docker.swarm.action.logs')}
            </Button>
            <Can action="MANAGE_DOCKER_SWARM_SERVICE">
              <Button
                size="small"
                icon={<EditOutlined />}
                disabled={!editable}
                title={editable ? undefined : t('docker.swarm.readbackMissing')}
                onClick={() => setEditor({ open: true, editing: row })}
              >
                {t('docker.swarm.action.edit')}
              </Button>
            </Can>
            <Can action="MANAGE_DOCKER_SWARM_SERVICE">
              <Button size="small" disabled={row.version === null} onClick={() => setImageFor(row)}>
                {t('docker.swarm.action.image')}
              </Button>
            </Can>
            <Can action="MANAGE_DOCKER_SWARM_SERVICE">
              <Button size="small" danger onClick={() => setRemoving(row)}>
                {t('docker.swarm.action.remove')}
              </Button>
            </Can>
          </Space>
        );
      },
    },
  ];

  const taskColumns: TableProps<SwarmTaskView>['columns'] = [
    { title: t('docker.swarm.column.name'), dataIndex: 'name', ellipsis: true },
    {
      title: t('docker.swarm.column.service'),
      dataIndex: 'serviceId',
      ellipsis: true,
      render: (serviceId: string) => (
        <IdentifierText
          id={serviceId}
          label={services?.find((service) => service.id === serviceId)?.name}
          copyable
        />
      ),
    },
    {
      title: t('docker.swarm.column.node'),
      dataIndex: 'nodeId',
      ellipsis: true,
      render: (nodeId: string) => (
        <IdentifierText
          id={nodeId}
          label={nodes?.find((node) => node.id === nodeId)?.name}
          copyable
        />
      ),
    },
    { title: t('docker.swarm.column.desiredState'), dataIndex: 'desiredState', width: 140 },
    {
      title: t('docker.swarm.column.state'),
      dataIndex: 'state',
      width: 120,
      render: (state: string) => <EnumTag domain="swarmTaskState" value={state} />,
    },
    {
      title: t('docker.containers.actions'),
      key: 'actions',
      width: 120,
      render: (_: unknown, row: SwarmTaskView) => (
        <Button
          size="small"
          icon={<FileTextOutlined />}
          onClick={() => setLogsFor({ kind: 'task', id: row.id, label: row.name })}
        >
          {t('docker.swarm.action.logs')}
        </Button>
      ),
    },
  ];

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Space size={8} wrap>
        <Button icon={<ReloadOutlined />} onClick={() => void reload()}>
          {t('common.refresh')}
        </Button>
        <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
          <Button onClick={() => setCluster('init')}>{t('docker.swarm.cluster.init')}</Button>
        </Can>
        <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
          <Button onClick={() => setCluster('join')}>{t('docker.swarm.cluster.join')}</Button>
        </Can>
        <Can action="MANAGE_DOCKER_SWARM_CLUSTER">
          <Button danger onClick={() => setCluster('leave')}>
            {t('docker.swarm.cluster.leave')}
          </Button>
        </Can>
      </Space>

      <Typography.Title level={5} style={{ margin: 'var(--lp-space-0)' }}>
        {t('docker.swarm.nodes')}
      </Typography.Title>
      <InlineFailures failures={[readFailures.nodes]} onRetry={() => void reload()} />
      <ReadableTable<SwarmNodeView>
        tableId="docker-swarm-nodes"
        rowKey="id"
        size="small"
        loading={!loaded}
        reading={nodes ?? null}
        emptyText={t('docker.swarm.nodes.empty')}
        columns={nodeColumns}
        pagination={{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }}
        scroll={{ x: 780 }}
      />

      <Space style={{ justifyContent: 'space-between', width: '100%' }}>
        <Typography.Title level={5} style={{ margin: 'var(--lp-space-0)' }}>
          {t('docker.swarm.services')}
        </Typography.Title>
        <Can action="MANAGE_DOCKER_SWARM_SERVICE">
          <Button
            type="primary"
            icon={<PlusOutlined />}
            onClick={() => setEditor({ open: true, editing: null })}
          >
            {t('docker.swarm.action.create')}
          </Button>
        </Can>
      </Space>
      <InlineFailures failures={[readFailures.services]} onRetry={() => void reload()} />
      <ReadableTable<SwarmServiceView>
        tableId="docker-swarm-services"
        rowKey="id"
        size="small"
        loading={!loaded}
        reading={services ?? null}
        emptyText={t('docker.swarm.services.empty')}
        columns={serviceColumns}
        pagination={{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }}
        scroll={{ x: 700 }}
      />

      <Typography.Title level={5} style={{ margin: 'var(--lp-space-0)' }}>
        {t('docker.swarm.tasks')}
      </Typography.Title>
      <InlineFailures failures={[readFailures.tasks]} onRetry={() => void reload()} />
      <ReadableTable<SwarmTaskView>
        tableId="docker-swarm-tasks"
        rowKey="id"
        size="small"
        loading={!loaded}
        reading={tasks ?? null}
        emptyText={t('docker.swarm.tasks.empty')}
        columns={taskColumns}
        pagination={{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }}
        scroll={{ x: 620 }}
      />

      <ServiceEditor
        agent={agent}
        open={editor.open}
        editing={editor.editing}
        report={props.report}
        onClose={() => setEditor({ open: false, editing: null })}
        onSaved={() => {
          setEditor({ open: false, editing: null });
          void reload();
        }}
      />

      <RemoveServiceDialog
        agent={agent}
        service={removing}
        report={props.report}
        onClose={() => setRemoving(null)}
      />
      <ImageDialog
        agent={agent}
        service={imageFor}
        report={props.report}
        onClose={() => setImageFor(null)}
      />
      <NodeEditDialog
        agent={agent}
        node={nodeEdit}
        report={props.report}
        onClose={() => setNodeEdit(null)}
      />
      <NodeRemoveDialog
        agent={agent}
        node={nodeRemove}
        report={props.report}
        onClose={() => setNodeRemove(null)}
      />
      {cluster !== null ? (
        <ClusterDialog
          agent={agent}
          action={cluster}
          report={props.report}
          onClose={() => setCluster(null)}
        />
      ) : null}
      <SwarmLogsDrawer
        agent={agent}
        target={logsFor}
        report={props.report}
        onClose={() => setLogsFor(null)}
      />

      <Space size={8}>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('docker.swarm.mutateHint')}
        </Typography.Text>
      </Space>
    </Space>
  );
}
