// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined } from '@ant-design/icons';
import { Button, Space, Typography } from 'antd';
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
import { useReport } from '../../../components/FailureReporter';
import { ReadableTable } from '../../../components/ReadableTable';
import { InlineFailures } from '../../../components/InlineFailures';
import { escalatedFailure } from '../../../components/failurePolicy';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { NodeEditDialog } from './SwarmNodeDialogs';
import { NodeRemoveDialog } from './SwarmNodeDialogs';
import { ServiceEditor } from './SwarmServiceEditor';
import { RemoveServiceDialog } from './SwarmServiceDialogs';
import { ImageDialog } from './SwarmServiceDialogs';
import { ClusterDialog } from './SwarmClusterDialog';
import { SwarmLogsDrawer } from './SwarmLogsDrawer';
import { swarmNodeColumns, swarmServiceColumns, swarmTaskColumns } from './swarmColumns';

export function SwarmPane(props: { agent: Agent }) {
  const { agent } = props;
  const onReadFailure = useReport('docker.swarm');
  const [readFailures, setReadFailures] = useState<{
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
  const [nodeDialog, setNodeDialog] = useState<{
    kind: 'edit' | 'remove';
    node: SwarmNodeView;
  } | null>(null);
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
    setReadFailures(next);
    onReadFailure(escalatedFailure(Object.values(next)));
  }, [agent.id, onReadFailure]);

  useEffect(() => {
    setLoaded(false);
    void reload();
  }, [reload]);

  const nodeColumns = swarmNodeColumns({
    onEdit: (node) => setNodeDialog({ kind: 'edit', node }),
    onRemove: (node) => setNodeDialog({ kind: 'remove', node }),
  });
  const serviceColumns = swarmServiceColumns({
    onLogs: setLogsFor,
    onEdit: (row) => setEditor({ open: true, editing: row }),
    onImage: setImageFor,
    onRemove: setRemoving,
  });
  const taskColumns = swarmTaskColumns({ nodes, services, onLogs: setLogsFor });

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
        onClose={() => setEditor({ open: false, editing: null })}
        onSaved={() => {
          setEditor({ open: false, editing: null });
          void reload();
        }}
      />

      <RemoveServiceDialog agent={agent} service={removing} onClose={() => setRemoving(null)} />
      <ImageDialog agent={agent} service={imageFor} onClose={() => setImageFor(null)} />
      <NodeEditDialog
        agent={agent}
        node={nodeDialog?.kind === 'edit' ? nodeDialog.node : null}
        onClose={() => setNodeDialog(null)}
      />
      <NodeRemoveDialog
        agent={agent}
        node={nodeDialog?.kind === 'remove' ? nodeDialog.node : null}
        onClose={() => setNodeDialog(null)}
      />
      {cluster !== null ? (
        <ClusterDialog agent={agent} action={cluster} onClose={() => setCluster(null)} />
      ) : null}
      <SwarmLogsDrawer agent={agent} target={logsFor} onClose={() => setLogsFor(null)} />

      <Space size={8}>
        <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
          {t('docker.swarm.mutateHint')}
        </Typography.Text>
      </Space>
    </Space>
  );
}
