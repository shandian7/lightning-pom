import { ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Collapse,
  Descriptions,
  Empty,
  Input,
  Modal,
  Space,
  Table,
  Tag,
  Timeline,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  approvePipelineStage,
  cancelPipelineRun,
  downloadPipelineArtifact,
  getPipelineLogs,
  getPipelineManifest,
  getPipelineRun,
  isFailure,
  listPipelineArtifacts,
  listPipelineStages,
  rerunPipeline,
  rejectPipelineStage,
  retryPipelineStage,
  type PipelineArtifactView,
  type PipelineLogEntry,
  type PipelineManifestEntry,
  type PipelineRunStatus,
  type PipelineRunView,
  type PipelineStageView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { Can } from '../../permissions/PermissionProvider';
import { PipelineChainEvents } from './PipelineChainEvents';
import { PipelineRunGraph } from './PipelineRunGraph';
import { PipelineStatusTag } from './PipelineStatusTag';

const ACTIVE: PipelineRunStatus[] = ['QUEUED', 'RUNNING', 'PAUSED'];
const TERMINAL_STAGES: PipelineStageView['status'][] = [
  'SUCCEEDED',
  'FAILED',
  'SKIPPED',
  'CANCELLED',
  'PARTIAL',
  'ABNORMAL',
];

function instanceLabel(stage: PipelineStageView): string {
  try {
    const value = JSON.parse(stage.matrixValuesJson) as {
      matrix?: Record<string, unknown>;
      repeatIndex?: number;
      repeatItem?: unknown;
    };
    const parts = Object.entries(value.matrix ?? {}).map(([key, item]) => {
      const text = typeof item === 'string' ? item : JSON.stringify(item);
      return `${key}=${text}`;
    });
    if (typeof value.repeatIndex === 'number') parts.push(`repeat=${value.repeatIndex}`);
    if (value.repeatItem != null) {
      parts.push(
        `item=${typeof value.repeatItem === 'string' ? value.repeatItem : JSON.stringify(value.repeatItem)}`,
      );
    }
    return `#${stage.instanceIndex}${parts.length ? ` · ${parts.join(' · ')}` : ''}`;
  } catch {
    return `#${stage.instanceIndex}`;
  }
}

export function PipelineRunDetail(props: {
  runId: string;
  definitionId: string;
  report: Reporter;
  onBack: () => void;
}) {
  const onReadFailure = props.report('pipeline-run');
  const onWriteFailure = props.report('pipeline-write');
  const [run, setRun] = useState<PipelineRunView | null>(null);
  const [stages, setStages] = useState<PipelineStageView[]>([]);
  const [artifacts, setArtifacts] = useState<PipelineArtifactView[]>([]);
  const [loading, setLoading] = useState(true);
  const [logStage, setLogStage] = useState<PipelineStageView | null>(null);
  const [manifest, setManifest] = useState<PipelineArtifactView | null>(null);
  const [decision, setDecision] = useState<{ stage: PipelineStageView; approve: boolean } | null>(
    null,
  );
  const [comment, setComment] = useState('');
  const [busy, setBusy] = useState(false);

  const reload = useCallback(async () => {
    setLoading(true);
    const [runAnswer, stageAnswer, artifactAnswer] = await Promise.all([
      getPipelineRun(props.runId),
      listPipelineStages(props.runId),
      listPipelineArtifacts(props.runId),
    ]);
    let good = true;
    if (isFailure(runAnswer)) {
      onReadFailure(runAnswer);
      good = false;
    } else setRun(runAnswer);
    if (isFailure(stageAnswer)) {
      onReadFailure(stageAnswer);
      good = false;
    } else setStages(stageAnswer);
    if (isFailure(artifactAnswer)) {
      onReadFailure(artifactAnswer);
      good = false;
    } else setArtifacts(artifactAnswer);
    if (good) onReadFailure(null);
    setLoading(false);
    return good;
  }, [props.runId, onReadFailure]);

  const { refresh } = useLiveRefresh(reload, {
    active: run !== null && ACTIVE.includes(run.status),
    subject: props.runId,
  });

  const inspectStage = (stageKey: string) => {
    const stage = stages.find((row) => row.stageKey === stageKey && row.rowRole === 'AGGREGATE');
    if (stage) setLogStage(stage);
  };

  const cancel = async () => {
    setBusy(true);
    const answer = await cancelPipelineRun(props.runId);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    void refresh();
  };

  const rerun = async () => {
    setBusy(true);
    const answer = await rerunPipeline(props.runId);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    window.location.hash = `#/pipelines/runs/${props.definitionId}/${answer.id}`;
  };

  const retryStage = useCallback(
    async (stage: PipelineStageView) => {
      setBusy(true);
      const answer = await retryPipelineStage(
        props.runId,
        stage.stageRunId,
        stage.parentStageRunId ? stage.instanceKey : undefined,
        stage.targetKey || undefined,
      );
      setBusy(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [props.runId, refresh, onWriteFailure],
  );

  const decide = async () => {
    if (!decision) return;
    setBusy(true);
    const answer = decision.approve
      ? await approvePipelineStage(props.runId, decision.stage.stageRunId, comment)
      : await rejectPipelineStage(props.runId, decision.stage.stageRunId, comment);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setDecision(null);
    setComment('');
    void refresh();
  };

  const download = async (artifact: PipelineArtifactView, entry: PipelineManifestEntry) => {
    const answer = await downloadPipelineArtifact(props.runId, artifact.id, entry.name);
    if (isFailure(answer)) return onWriteFailure(answer);
    const url = URL.createObjectURL(answer.blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = answer.filename;
    anchor.click();
    URL.revokeObjectURL(url);
  };

  const stageItems = useMemo(
    () =>
      stages
        .filter((stage) => stage.rowRole === 'AGGREGATE')
        .sort((left, right) => {
          const leftPosition =
            run?.definitionSnapshot.stages.find((stage) => stage.stageKey === left.stageKey)
              ?.positionIndex ?? 0;
          const rightPosition =
            run?.definitionSnapshot.stages.find((stage) => stage.stageKey === right.stageKey)
              ?.positionIndex ?? 0;
          return leftPosition - rightPosition || left.instanceIndex - right.instanceIndex;
        })
        .map((stage) => {
          const definition = run?.definitionSnapshot.stages.find(
            (candidate) => candidate.stageKey === stage.stageKey,
          );
          const upstream = definition?.config.upstreamStageKey
            ? run?.definitionSnapshot.stages.find(
                (candidate) => candidate.stageKey === definition.config.upstreamStageKey,
              )
            : null;
          const configId =
            definition?.kind === 'BUILD'
              ? definition.config.buildConfigId
              : definition?.kind === 'RELEASE'
                ? upstream?.config.buildConfigId
                : null;
          const scriptId = definition?.kind === 'SCRIPT' ? definition.config.scriptId : null;
          return {
            key: stage.stageRunId,
            color:
              stage.status === 'FAILED' || stage.status === 'ABNORMAL'
                ? 'red'
                : stage.status === 'RUNNING'
                  ? 'blue'
                  : stage.status === 'SUCCEEDED'
                    ? 'green'
                    : 'gray',
            content: (
              <Space orientation="vertical">
                <Space wrap>
                  <Typography.Text strong>{stage.stageKey}</Typography.Text>
                  {stage.parentStageRunId ? (
                    <Tag color="purple">
                      {t('pipelines.instance')} {instanceLabel(stage)}
                    </Tag>
                  ) : null}
                  {stage.targetKey ? <Tag color="blue">{stage.targetKey}</Tag> : null}
                  <Tag>{stage.status}</Tag>
                  {definition?.parallelGroup ? (
                    <Tag color="blue">{definition.parallelGroup}</Tag>
                  ) : null}
                  {stage.reason ? <Tag color="warning">{stage.reason}</Tag> : null}
                  <Button size="small" onClick={() => setLogStage(stage)}>
                    {t('pipelines.logs')}
                  </Button>
                  {TERMINAL_STAGES.includes(stage.status) ? (
                    <Can action="RUN_PIPELINES">
                      <Button size="small" loading={busy} onClick={() => void retryStage(stage)}>
                        {t('pipelines.retryStage')}
                      </Button>
                    </Can>
                  ) : null}
                </Space>
                {stage.errorCode ? (
                  <Typography.Text type="danger">
                    {stage.errorCode}: {stage.errorMessage}
                  </Typography.Text>
                ) : null}
                {stage.cancelRequestedAtEpochMillis != null ||
                stage.cancelAckResult != null ||
                stage.cancelAckAtEpochMillis != null ? (
                  <Typography.Text>
                    {t('pipelines.cancelAck')}:{' '}
                    {stage.cancelAckResult ?? t('pipelines.cancelUnconfirmed')}
                    {stage.cancelAckAtEpochMillis != null
                      ? ` · cancelAckAtEpochMillis=${stage.cancelAckAtEpochMillis}`
                      : null}
                  </Typography.Text>
                ) : null}
                {stage.buildRunId ? (
                  configId ? (
                    <Typography.Link href={`#/builds/configs/${configId}/runs/${stage.buildRunId}`}>
                      buildRunId={stage.buildRunId}
                    </Typography.Link>
                  ) : (
                    <Typography.Text>buildRunId={stage.buildRunId}</Typography.Text>
                  )
                ) : null}
                {stage.releaseBatchIds.length || stage.releaseBatchId
                  ? (stage.releaseBatchIds.length
                      ? stage.releaseBatchIds
                      : [stage.releaseBatchId as string]
                    ).map((batchId) =>
                      configId && stage.releaseBatchIds.length <= 1 ? (
                        <Typography.Link
                          key={batchId}
                          href={`#/builds/configs/${configId}/release/${batchId}`}
                        >
                          releaseBatchId={batchId}
                        </Typography.Link>
                      ) : (
                        <Typography.Text key={batchId}>releaseBatchId={batchId}</Typography.Text>
                      ),
                    )
                  : null}
                {stage.scriptRunId ? (
                  scriptId ? (
                    <Typography.Link href={`#/scripts/${scriptId}/history/${stage.scriptRunId}`}>
                      scriptRunId={stage.scriptRunId}
                    </Typography.Link>
                  ) : (
                    <Typography.Text>scriptRunId={stage.scriptRunId}</Typography.Text>
                  )
                ) : null}
                {stage.notificationDeliveryId ? (
                  <Typography.Text>
                    notificationDeliveryId={stage.notificationDeliveryId}
                  </Typography.Text>
                ) : null}
                {stage.notificationStatus ? (
                  <Tag color={stage.notificationStatus === 'DEAD' ? 'error' : 'default'}>
                    {stage.notificationStatus}
                  </Tag>
                ) : null}
                {stage.notificationLastError ? (
                  <Typography.Text type="danger">{stage.notificationLastError}</Typography.Text>
                ) : null}
                {stage.approval ? (
                  <Space orientation="vertical">
                    <Typography.Text>
                      {t('pipelines.approval.status')}: {stage.approval.status}
                    </Typography.Text>
                    <Typography.Text>
                      {t('pipelines.approval.approvers')}: {stage.approval.approverIds.join(', ')}
                    </Typography.Text>
                    <Typography.Text>
                      {t('pipelines.approval.deadline')}:{' '}
                      {new Date(stage.approval.deadlineAtEpochMillis).toLocaleString()}
                    </Typography.Text>
                    <Typography.Text>
                      {t('pipelines.approval.quorum')}:{' '}
                      {stage.approval.votes.filter((vote) => vote.decision === 'APPROVE').length}/
                      {definition?.orchestration?.approval?.quorum ?? 1}
                    </Typography.Text>
                    {stage.approval.votes.length ? (
                      <ul>
                        {stage.approval.votes.map((vote) => (
                          <li key={vote.approverId}>
                            {vote.approverId}: {vote.decision}
                            {vote.comment ? ` · ${vote.comment}` : ''}
                          </li>
                        ))}
                      </ul>
                    ) : null}
                    {stage.status === 'WAITING_APPROVAL' && stage.approval.status === 'PENDING' ? (
                      <Can action="APPROVE_PIPELINES">
                        <Space>
                          <Button
                            type="primary"
                            onClick={() => {
                              setComment('');
                              setDecision({ stage, approve: true });
                            }}
                          >
                            {t('pipelines.approval.approve')}
                          </Button>
                          <Button
                            danger
                            onClick={() => {
                              setComment('');
                              setDecision({ stage, approve: false });
                            }}
                          >
                            {t('pipelines.approval.reject')}
                          </Button>
                        </Space>
                      </Can>
                    ) : null}
                  </Space>
                ) : null}
                <Collapse
                  size="small"
                  items={[
                    {
                      key: 'config',
                      label: t('pipelines.stageConfig'),
                      children: (
                        <pre style={{ maxHeight: 240, overflow: 'auto' }}>{stage.configJson}</pre>
                      ),
                    },
                    {
                      key: 'resolved',
                      label: t('pipelines.resolvedConfig'),
                      children: (
                        <pre style={{ maxHeight: 240, overflow: 'auto' }}>
                          {stage.resolvedConfigJson}
                        </pre>
                      ),
                    },
                  ]}
                />
              </Space>
            ),
          };
        }),
    [stages, run, busy, retryStage],
  );

  const timeline = useMemo(() => {
    const byId = new Map(
      stageItems.map((item) => [item.key, stages.find((stage) => stage.stageRunId === item.key)]),
    );
    const children = (parentId: string) =>
      stageItems.filter((item) => byId.get(item.key)?.parentStageRunId === parentId);
    return stageItems.flatMap((item) => {
      const stage = byId.get(item.key);
      if (!stage || stage.parentStageRunId) return [];
      const instances = children(stage.stageRunId);
      if (!instances.length) return [item];
      return [
        {
          ...item,
          content: (
            <>
              {item.content}
              <Collapse
                size="small"
                items={[
                  {
                    key: 'instances',
                    label: `${t('pipelines.instances')} (${instances.length})`,
                    children: <Timeline items={instances} />,
                  },
                ]}
              />
            </>
          ),
        },
      ];
    });
  }, [stageItems, stages]);

  if (!run && !loading) {
    return (
      <Alert
        type="error"
        title={t('permission.denied')}
        action={<Button onClick={props.onBack}>{t('common.close')}</Button>}
      />
    );
  }

  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Button onClick={props.onBack}>← {t('pipelines.title')}</Button>
          <Typography.Title level={3}>
            {run?.definitionSnapshot.name ?? props.runId} · #{run?.runNo ?? ''}
          </Typography.Title>
          {run ? <PipelineStatusTag status={run.status} /> : null}
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
          <Can action="CANCEL_PIPELINES">
            {run && ACTIVE.includes(run.status) ? (
              <Button danger loading={busy} onClick={() => void cancel()}>
                {t('pipelines.cancel')}
              </Button>
            ) : null}
          </Can>
          <Can action="RUN_PIPELINES">
            {run && !ACTIVE.includes(run.status) && run.status !== 'SUCCEEDED' ? (
              <Button loading={busy} onClick={() => void rerun()}>
                {t('pipelines.rerun')}
              </Button>
            ) : null}
          </Can>
        </Space>
        {run?.status === 'ABNORMAL' ? <Alert type="error" title={t('pipelines.abnormal')} /> : null}
        {run?.executionMode === 'DRY_RUN' ? (
          <Alert type="info" title={t('pipelines.dryRun')} />
        ) : null}
        {run ? (
          <Descriptions
            column={2}
            items={[
              {
                key: 'status',
                label: t('common.status'),
                children: <PipelineStatusTag status={run.status} />,
              },
              { key: 'trigger', label: 'triggerSource', children: run.triggerSource },
              { key: 'actor', label: 'triggeredBy', children: run.triggeredBy },
              { key: 'mode', label: 'executionMode', children: run.executionMode },
              { key: 'parent', label: 'parentRunId', children: run.parentRunId ?? '—' },
              { key: 'root', label: 'rootRunId', children: run.rootRunId ?? '—' },
              { key: 'chainDepth', label: 'chainDepth', children: run.chainDepth },
              { key: 'callDepth', label: 'callDepth', children: run.callDepth },
              {
                key: 'started',
                label: 'startedAtEpochMillis',
                children: run.startedAtEpochMillis ?? '—',
              },
              {
                key: 'ended',
                label: 'endedAtEpochMillis',
                children: run.endedAtEpochMillis ?? '—',
              },
              { key: 'error', label: 'errorCode', children: run.errorCode ?? '—' },
            ]}
          />
        ) : null}
        {run ? (
          <PipelineRunGraph
            runId={run.id}
            active={ACTIVE.includes(run.status)}
            snapshot={run.definitionSnapshot}
            run={run}
            report={props.report}
            onInspectStage={inspectStage}
          />
        ) : null}
        {run ? <PipelineChainEvents runId={run.id} report={props.report} /> : null}
        <Typography.Title level={4}>{t('pipelines.timeline')}</Typography.Title>
        {timeline.length ? <Timeline items={timeline} /> : <Empty />}
        <Typography.Title level={4} id="pipeline-artifacts">
          {t('pipelines.artifacts')}
        </Typography.Title>
        <Table
          rowKey="id"
          dataSource={artifacts}
          columns={[
            { title: 'buildNo', dataIndex: 'buildNo' },
            {
              title: t('common.status'),
              dataIndex: 'status',
              render: (status: string) => <Tag>{status}</Tag>,
            },
            { title: t('common.bytes'), dataIndex: 'totalBytes' },
            {
              title: t('common.actions'),
              render: (_: unknown, row: PipelineArtifactView) => (
                <Button disabled={row.status !== 'AVAILABLE'} onClick={() => setManifest(row)}>
                  {t('pipelines.manifest')}
                </Button>
              ),
            },
          ]}
          pagination={false}
        />
        {run ? (
          <Collapse
            items={[
              {
                key: 'snapshot',
                label: t('pipelines.snapshot'),
                children: <pre>{JSON.stringify(run.definitionSnapshot, null, 2)}</pre>,
              },
            ]}
          />
        ) : null}
      </Space>
      {decision ? (
        <Modal
          title={
            decision.approve ? t('pipelines.approval.approve') : t('pipelines.approval.reject')
          }
          open
          onOk={() => void decide()}
          onCancel={() => setDecision(null)}
          confirmLoading={busy}
        >
          <Input.TextArea
            value={comment}
            onChange={(event) => setComment(event.target.value)}
            placeholder={t('pipelines.approval.comment')}
            autoSize={{ minRows: 3, maxRows: 6 }}
          />
        </Modal>
      ) : null}
      {logStage ? (
        <StageLogModal
          stage={logStage}
          runId={props.runId}
          onClose={() => setLogStage(null)}
          report={props.report}
        />
      ) : null}
      {manifest ? (
        <ManifestModal
          artifact={manifest}
          runId={props.runId}
          onClose={() => setManifest(null)}
          onDownload={(entry) => void download(manifest, entry)}
          report={props.report}
        />
      ) : null}
    </Card>
  );
}

function StageLogModal(props: {
  stage: PipelineStageView;
  runId: string;
  onClose: () => void;
  report: Reporter;
}) {
  const [entries, setEntries] = useState<PipelineLogEntry[]>([]);
  const [nextSeq, setNextSeq] = useState(1);
  const [done, setDone] = useState(false);
  const [truncated, setTruncated] = useState(false);

  const read = useCallback(async () => {
    const answer = await getPipelineLogs(props.runId, props.stage.stageRunId, nextSeq, 200);
    if (isFailure(answer)) {
      props.report('pipeline-logs')(answer);
      return;
    }
    setEntries((rows) => [...rows, ...answer.entries]);
    setNextSeq(answer.nextSeq);
    setDone(answer.done);
    setTruncated(answer.truncated);
  }, [props.runId, props.stage.stageRunId, nextSeq, props.report]);

  useEffect(() => {
    void read();
    if (done) return;
    const timer = window.setInterval(() => void read(), 1500);
    return () => window.clearInterval(timer);
  }, [done, read]);

  return (
    <Modal
      title={`${t('pipelines.logs')} · ${props.stage.stageKey}`}
      open
      onCancel={props.onClose}
      footer={<Button onClick={props.onClose}>{t('common.close')}</Button>}
      width={900}
    >
      {props.stage.configJson.includes('scriptId') ? (
        <Alert type="info" title={t('pipelines.noScriptOutput')} />
      ) : null}
      {truncated ? <Alert type="warning" title={t('common.truncated')} /> : null}
      <pre>{entries.map((entry) => `[${entry.seq}] ${entry.stream} ${entry.text}`).join('\n')}</pre>
      {!done ? <Typography.Text type="secondary">{t('app.loadingScreen')}</Typography.Text> : null}
    </Modal>
  );
}

function ManifestModal(props: {
  artifact: PipelineArtifactView;
  runId: string;
  onClose: () => void;
  onDownload: (entry: PipelineManifestEntry) => void;
  report: Reporter;
}) {
  const [entries, setEntries] = useState<PipelineManifestEntry[]>([]);
  const [loading, setLoading] = useState(true);
  const load = useCallback(async () => {
    setLoading(true);
    const answer = await getPipelineManifest(props.runId, props.artifact.id, undefined, 200);
    setLoading(false);
    if (isFailure(answer)) return props.report('pipeline-manifest')(answer);
    setEntries(answer.entries);
  }, [props.runId, props.artifact.id, props.report]);
  useEffect(() => {
    void load();
  }, [load]);
  return (
    <Modal
      title={t('pipelines.manifest')}
      open
      onCancel={props.onClose}
      footer={<Button onClick={props.onClose}>{t('common.close')}</Button>}
      width={800}
    >
      <Table
        rowKey="name"
        loading={loading}
        dataSource={entries}
        columns={[
          { title: 'name', dataIndex: 'name' },
          { title: 'kind', dataIndex: 'kind' },
          { title: t('common.bytes'), dataIndex: 'sizeBytes' },
          {
            title: t('common.actions'),
            render: (_: unknown, row: PipelineManifestEntry) => (
              <Button onClick={() => props.onDownload(row)}>{t('pipelines.download')}</Button>
            ),
          },
        ]}
        pagination={false}
      />
    </Modal>
  );
}
