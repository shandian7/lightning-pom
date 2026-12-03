import { ArrowLeftOutlined, ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Collapse,
  Descriptions,
  Empty,
  Input,
  Modal,
  Popconfirm,
  Space,
  Table,
  Tag,
  Timeline,
  Typography,
} from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  approvePipelineStage,
  cancelPipelineRun,
  downloadPipelineArtifact,
  getPipelineLogs,
  getPipelineManifest,
  getPipelineRun,
  isCrossTenantRunView,
  isFailure,
  listPipelineArtifacts,
  listPipelineStages,
  rerunPipeline,
  rejectPipelineStage,
  retryPipelineStage,
  type CrossTenantRunView,
  type Failure,
  type PipelineArtifactView,
  type PipelineLogEntry,
  type PipelineManifestEntry,
  type PipelineRunStatus,
  type PipelineRunView,
  type PipelineStageView,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { when } from '../../utils/time';
import { Can } from '../../permissions/PermissionProvider';
import { PipelineChainEvents } from './PipelineChainEvents';
import { PipelineRunGraph } from './PipelineRunGraph';
import { PipelineStatusTag } from './PipelineStatusTag';
import {
  approvalDecisionKey,
  approvalStatusKey,
  artifactStatusKey,
  cancelOutcomeKey,
  executionModeKey,
  notificationStatusKey,
  runStatusKey,
  statusColor,
  triggerSourceKey,
} from './i18n/labels';

const ACTIVE: PipelineRunStatus[] = ['QUEUED', 'RUNNING', 'PAUSED'];
/** Only a stage that did not finish its work can be retried; a success has nothing to redo. */
const RETRYABLE_STAGES: PipelineStageView['status'][] = ['FAILED', 'ABNORMAL', 'PARTIAL'];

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

function CrossTenantRunPanel(props: {
  run: CrossTenantRunView;
  loading: boolean;
  onRefresh: () => void;
  onBack: () => void;
}) {
  return (
    <Card>
      <Space orientation="vertical" size={16} style={{ width: '100%' }}>
        <Space wrap>
          <Button onClick={props.onBack}>{t('pipelines.crossTenant.backToPipelines')}</Button>
          <Typography.Title level={3}>{t('pipelines.crossTenant.title')}</Typography.Title>
          <PipelineStatusTag status={props.run.status} />
          <Button icon={<ReloadOutlined />} loading={props.loading} onClick={props.onRefresh} />
        </Space>
        <Descriptions
          column={1}
          size="small"
          items={[
            { key: 'id', label: t('pipelines.field.runId'), children: props.run.id },
            {
              key: 'definition',
              label: t('pipelines.field.definitionId'),
              children: props.run.definitionId,
            },
            {
              key: 'error',
              label: t('pipelines.field.errorCode'),
              children: props.run.errorCode ?? '—',
            },
            {
              key: 'message',
              label: t('pipelines.field.errorMessage'),
              children: props.run.errorMessage ?? '—',
            },
            {
              key: 'started',
              label: t('pipelines.field.startedAt'),
              children: when(props.run.startedAtEpochMillis),
            },
            {
              key: 'ended',
              label: t('pipelines.field.endedAt'),
              children: when(props.run.endedAtEpochMillis),
            },
          ]}
        />
        {props.run.outputsAllowed ? (
          <div>
            <Typography.Text strong>{t('pipelines.field.outputs')}</Typography.Text>
            <pre style={{ maxHeight: 240, overflow: 'auto', margin: 'var(--lp-space-1) 0 0' }}>
              {JSON.stringify(props.run.outputs, null, 2)}
            </pre>
          </div>
        ) : (
          <Alert type="info" title={t('pipelines.crossTenant.outputsHidden')} />
        )}
      </Space>
    </Card>
  );
}

export function PipelineRunDetail(props: {
  runId: string;
  definitionId: string;
  report: Reporter;
  onBack: () => void;
}) {
  const onReadFailure = props.report('pipeline-run');
  const onWriteFailure = props.report('pipeline-write');
  const [readFailures, setReadFailures] = useState<{
    run?: Failure;
    stages?: Failure;
    artifacts?: Failure;
  }>({});
  const [run, setRun] = useState<PipelineRunView | null>(null);
  const [crossTenantRun, setCrossTenantRun] = useState<CrossTenantRunView | null>(null);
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
  /** The stage whose retry is in flight; the other retry buttons disable rather than spin. */
  const [retryingStage, setRetryingStage] = useState<string | null>(null);
  const definitionByKey = useMemo(
    () => new Map((run?.definitionSnapshot.stages ?? []).map((stage) => [stage.stageKey, stage])),
    [run?.definitionSnapshot.stages],
  );
  const stageByRunId = useMemo(
    () => new Map(stages.map((stage) => [stage.stageRunId, stage])),
    [stages],
  );

  const reload = useCallback(async () => {
    setLoading(true);
    const runAnswer = await getPipelineRun(props.runId);
    if (isFailure(runAnswer)) {
      setReadFailures((current) => ({ ...current, run: runAnswer }));
      onReadFailure(escalatedFailure([runAnswer]));
      setLoading(false);
      return false;
    }
    if (isCrossTenantRunView(runAnswer)) {
      setReadFailures({});
      setCrossTenantRun(runAnswer);
      setRun(null);
      setStages([]);
      setArtifacts([]);
      onReadFailure(null);
      setLoading(false);
      return true;
    }
    setCrossTenantRun(null);
    setRun(runAnswer);
    const [stageAnswer, artifactAnswer] = await Promise.all([
      listPipelineStages(props.runId),
      listPipelineArtifacts(props.runId),
    ]);
    const failures: { stages?: Failure; artifacts?: Failure } = {};
    if (isFailure(stageAnswer)) {
      failures.stages = stageAnswer;
    } else {
      setStages(stageAnswer);
    }
    if (isFailure(artifactAnswer)) {
      failures.artifacts = artifactAnswer;
    } else {
      setArtifacts(artifactAnswer);
    }
    setReadFailures(failures);
    onReadFailure(escalatedFailure(Object.values(failures)));
    setLoading(false);
    return Object.keys(failures).length === 0;
  }, [props.runId, onReadFailure]);

  const currentStatus = run?.status ?? crossTenantRun?.status;
  const { refresh } = useLiveRefresh(reload, {
    active: currentStatus != null && ACTIVE.includes(currentStatus),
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
      // The spinner belongs to the stage being retried: a shared flag used to spin every retry button
      // on the screen at once, which said "all of these are running" about one click.
      setRetryingStage(stage.stageRunId);
      const answer = await retryPipelineStage(
        props.runId,
        stage.stageRunId,
        stage.parentStageRunId ? stage.instanceKey : undefined,
        stage.targetKey || undefined,
      );
      setRetryingStage(null);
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
          const leftPosition = definitionByKey.get(left.stageKey)?.positionIndex ?? 0;
          const rightPosition = definitionByKey.get(right.stageKey)?.positionIndex ?? 0;
          return leftPosition - rightPosition || left.instanceIndex - right.instanceIndex;
        })
        .map((stage) => {
          const definition = definitionByKey.get(stage.stageKey);
          const upstream = definition?.config.upstreamStageKey
            ? definitionByKey.get(definition.config.upstreamStageKey)
            : undefined;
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
                  <Tag color={statusColor(stage.status)}>{t(runStatusKey(stage.status))}</Tag>
                  {definition?.parallelGroup ? (
                    <Tag color="blue">{definition.parallelGroup}</Tag>
                  ) : null}
                  {stage.reason ? <Tag color="warning">{stage.reason}</Tag> : null}
                  <Button size="small" onClick={() => setLogStage(stage)}>
                    {t('pipelines.logs')}
                  </Button>
                  {RETRYABLE_STAGES.includes(stage.status) ? (
                    <Can action="RUN_PIPELINES">
                      <Button
                        size="small"
                        loading={retryingStage === stage.stageRunId}
                        disabled={retryingStage !== null && retryingStage !== stage.stageRunId}
                        onClick={() => void retryStage(stage)}
                      >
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
                    {stage.cancelAckResult
                      ? t(cancelOutcomeKey(stage.cancelAckResult))
                      : t('pipelines.cancelUnconfirmed')}
                    {stage.cancelAckAtEpochMillis != null
                      ? ` · ${t('pipelines.field.cancelAckAt')}: ${when(stage.cancelAckAtEpochMillis)}`
                      : null}
                  </Typography.Text>
                ) : null}
                {stage.buildRunId ? (
                  configId ? (
                    <Typography.Link href={`#/builds/configs/${configId}/runs/${stage.buildRunId}`}>
                      {t('pipelines.field.buildRunId')}: {stage.buildRunId}
                    </Typography.Link>
                  ) : (
                    <Typography.Text>
                      {t('pipelines.field.buildRunId')}: {stage.buildRunId}
                    </Typography.Text>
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
                          {t('pipelines.field.releaseBatchId')}: {batchId}
                        </Typography.Link>
                      ) : (
                        <Typography.Text key={batchId}>
                          {t('pipelines.field.releaseBatchId')}: {batchId}
                        </Typography.Text>
                      ),
                    )
                  : null}
                {stage.scriptRunId ? (
                  scriptId ? (
                    <Typography.Link href={`#/scripts/${scriptId}/history/${stage.scriptRunId}`}>
                      {t('pipelines.field.scriptRunId')}: {stage.scriptRunId}
                    </Typography.Link>
                  ) : (
                    <Typography.Text>
                      {t('pipelines.field.scriptRunId')}: {stage.scriptRunId}
                    </Typography.Text>
                  )
                ) : null}
                {stage.notificationDeliveryId ? (
                  <Typography.Text>
                    {t('pipelines.field.notificationDeliveryId')}: {stage.notificationDeliveryId}
                  </Typography.Text>
                ) : null}
                {stage.notificationStatus ? (
                  <Tag color={statusColor(stage.notificationStatus)}>
                    {t(notificationStatusKey(stage.notificationStatus))}
                  </Tag>
                ) : null}
                {stage.notificationLastError ? (
                  <Typography.Text type="danger">{stage.notificationLastError}</Typography.Text>
                ) : null}
                {stage.approval ? (
                  <Space orientation="vertical">
                    <Typography.Text>
                      {t('pipelines.approval.status')}:{' '}
                      {t(approvalStatusKey(stage.approval.status))}
                    </Typography.Text>
                    <Typography.Text>
                      {t('pipelines.approval.approvers')}: {stage.approval.approverIds.join(', ')}
                    </Typography.Text>
                    <Typography.Text>
                      {t('pipelines.approval.deadline')}:{' '}
                      {when(stage.approval.deadlineAtEpochMillis)}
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
                            {vote.approverId}: {t(approvalDecisionKey(vote.decision))}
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
    [stages, definitionByKey, busy, retryingStage, retryStage],
  );

  const timeline = useMemo(() => {
    const childrenByParent = new Map<string, typeof stageItems>();
    for (const item of stageItems) {
      const parentId = stageByRunId.get(item.key)?.parentStageRunId;
      if (!parentId) continue;
      const siblings = childrenByParent.get(parentId) ?? [];
      siblings.push(item);
      childrenByParent.set(parentId, siblings);
    }
    return stageItems.flatMap((item) => {
      const stage = stageByRunId.get(item.key);
      if (!stage || stage.parentStageRunId) return [];
      const instances = childrenByParent.get(stage.stageRunId) ?? [];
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
  }, [stageItems, stageByRunId]);

  if (crossTenantRun) {
    return (
      <CrossTenantRunPanel
        run={crossTenantRun}
        loading={loading}
        onRefresh={() => void refresh()}
        onBack={props.onBack}
      />
    );
  }

  if (!run && !loading && readFailures.run !== undefined) {
    return (
      <Card>
        <Space orientation="vertical" size={16} style={{ width: '100%' }}>
          <InlineFailures failures={[readFailures.run]} onRetry={() => void refresh()} />
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
        </Space>
      </Card>
    );
  }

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
        <InlineFailures
          failures={[readFailures.run, readFailures.stages, readFailures.artifacts]}
          onRetry={() => void refresh()}
        />
        <Space wrap>
          <Button icon={<ArrowLeftOutlined aria-hidden="true" />} onClick={props.onBack}>
            {t('pipelines.title')}
          </Button>
          <Typography.Title level={3}>
            {run?.definitionSnapshot.name ?? props.runId} · #{run?.runNo ?? ''}
          </Typography.Title>
          {run ? <PipelineStatusTag status={run.status} /> : null}
          <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void refresh()} />
          <Can action="CANCEL_PIPELINES">
            {run && ACTIVE.includes(run.status) ? (
              <Popconfirm
                title={t('pipelines.cancelConfirm')}
                description={t('pipelines.cancelConfirmBody')}
                okText={t('pipelines.cancelConfirmOk')}
                cancelText={t('common.rethink')}
                okButtonProps={{ danger: true }}
                onConfirm={() => void cancel()}
              >
                <Button danger loading={busy}>
                  {t('pipelines.cancel')}
                </Button>
              </Popconfirm>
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
              {
                key: 'trigger',
                label: t('pipelines.field.triggerSource'),
                children: t(triggerSourceKey(run.triggerSource)),
              },
              { key: 'actor', label: t('pipelines.field.triggeredBy'), children: run.triggeredBy },
              {
                key: 'mode',
                label: t('pipelines.field.executionMode'),
                children: t(executionModeKey(run.executionMode)),
              },
              {
                key: 'parent',
                label: t('pipelines.field.parentRunId'),
                children: run.parentRunId ?? '—',
              },
              {
                key: 'root',
                label: t('pipelines.field.rootRunId'),
                children: run.rootRunId ?? '—',
              },
              {
                key: 'chainDepth',
                label: t('pipelines.field.chainDepth'),
                children: run.chainDepth,
              },
              {
                key: 'callDepth',
                label: t('pipelines.field.callDepth'),
                children: run.callDepth,
              },
              {
                key: 'started',
                label: t('pipelines.field.startedAt'),
                children: when(run.startedAtEpochMillis),
              },
              {
                key: 'ended',
                label: t('pipelines.field.endedAt'),
                children: when(run.endedAtEpochMillis),
              },
              {
                key: 'error',
                label: t('pipelines.field.errorCode'),
                children: run.errorCode ?? '—',
              },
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
            { title: t('pipelines.field.buildNo'), dataIndex: 'buildNo' },
            {
              title: t('common.status'),
              dataIndex: 'status',
              render: (status: string) => (
                <Tag color={statusColor(status)}>{t(artifactStatusKey(status))}</Tag>
              ),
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
                children: (
                  <>
                    <Typography.Text type="secondary">
                      {run.definitionSnapshot.name} · v{run.definitionSnapshot.definitionVersion} ·{' '}
                      {run.definitionSnapshot.stages.length} {t('pipelines.stages')}
                    </Typography.Text>
                    <pre>{JSON.stringify(run.definitionSnapshot, null, 2)}</pre>
                  </>
                ),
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
          scriptStage={definitionByKey.get(logStage.stageKey)?.kind === 'SCRIPT'}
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

const LOG_PAGE_LIMIT = 200;
const LOG_POLL_MILLIS = 1_500;
const LOG_BURST_PAGES = 5;
const LOG_TAIL_ENTRIES = 2_000;
const LOG_TAIL_BYTES = 512 * 1024;
const logEncoder = new TextEncoder();

type LogReadResult = 'page' | 'caught' | 'done' | 'failed' | 'stale';

function logLine(entry: PipelineLogEntry): string {
  return `[${entry.seq}] ${entry.stream} ${entry.text}`;
}

function logEntryBytes(entry: PipelineLogEntry): number {
  return logEncoder.encode(logLine(entry)).byteLength;
}

function StageLogModal(props: {
  stage: PipelineStageView;
  /** The definition says this stage is a script, which is a fact about the definition, not a guess from
   *  the config's text: a script's output lives in its own run record, not in this transcript. */
  scriptStage: boolean;
  runId: string;
  onClose: () => void;
  report: Reporter;
}) {
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
  const [readEpoch, setReadEpoch] = useState(0);
  const [entries, setEntries] = useState<PipelineLogEntry[]>([]);
  const [done, setDone] = useState(false);
  const [truncated, setTruncated] = useState(false);
  const [dropped, setDropped] = useState(0);
  const cursor = useRef(1);
  const lastSeq = useRef(0);
  const entriesRef = useRef<PipelineLogEntry[]>([]);
  const bytes = useRef(0);
  const droppedRef = useRef(0);
  const generation = useRef(0);
  const onFailureRef = useRef(props.report('pipeline-logs'));
  onFailureRef.current = props.report('pipeline-logs');

  const readPage = useCallback(
    async (currentGeneration: number): Promise<LogReadResult> => {
      const answer = await getPipelineLogs(
        props.runId,
        props.stage.stageRunId,
        cursor.current,
        LOG_PAGE_LIMIT,
      );
      if (generation.current !== currentGeneration) {
        return 'stale';
      }
      if (isFailure(answer)) {
        setReadFailure(answer);
        onFailureRef.current(escalatedFailure([answer]));
        return 'failed';
      }
      setReadFailure(null);
      const fresh = answer.entries
        .filter((entry) => entry.seq > lastSeq.current)
        .sort((left, right) => left.seq - right.seq)
        .filter((entry, index, all) => index === 0 || entry.seq !== all[index - 1]?.seq);
      const merged = [...entriesRef.current, ...fresh];
      let mergedBytes = bytes.current;
      for (const entry of fresh) {
        mergedBytes += logEntryBytes(entry);
        lastSeq.current = Math.max(lastSeq.current, entry.seq);
      }
      cursor.current = Math.max(cursor.current, answer.nextSeq, lastSeq.current);
      let removed = 0;
      while (merged.length > LOG_TAIL_ENTRIES || mergedBytes > LOG_TAIL_BYTES) {
        const oldest = merged.shift();
        if (oldest === undefined) {
          break;
        }
        mergedBytes -= logEntryBytes(oldest);
        removed += 1;
      }
      entriesRef.current = merged;
      bytes.current = mergedBytes;
      if (removed > 0) {
        droppedRef.current += removed;
      }
      setEntries(merged);
      setDropped(droppedRef.current);
      setDone(answer.done);
      setTruncated(answer.truncated);
      onFailureRef.current(null);
      if (answer.done) {
        return 'done';
      }
      return answer.entries.length < LOG_PAGE_LIMIT ? 'caught' : 'page';
    },
    [props.runId, props.stage.stageRunId],
  );

  useEffect(() => {
    const currentGeneration = ++generation.current;
    cursor.current = 1;
    lastSeq.current = 0;
    entriesRef.current = [];
    bytes.current = 0;
    droppedRef.current = 0;
    setEntries([]);
    setDone(false);
    setTruncated(false);
    setDropped(0);

    let cancelled = false;
    let pumping = false;
    let timer: number | null = null;
    const clearTimer = () => {
      if (timer !== null) {
        window.clearTimeout(timer);
        timer = null;
      }
    };
    const schedule = (delay: number) => {
      if (!cancelled) {
        timer = window.setTimeout(() => {
          timer = null;
          void pump();
        }, delay);
      }
    };
    const pump = async () => {
      if (cancelled || pumping || document.visibilityState !== 'visible') {
        return;
      }
      pumping = true;
      try {
        for (let page = 0; page < LOG_BURST_PAGES; page += 1) {
          if (cancelled || document.visibilityState !== 'visible') {
            return;
          }
          const result = await readPage(currentGeneration);
          if (cancelled || result === 'stale' || result === 'done') {
            return;
          }
          if (result === 'failed' || result === 'caught') {
            schedule(LOG_POLL_MILLIS);
            return;
          }
        }
        schedule(0);
      } finally {
        pumping = false;
      }
    };
    const onVisibility = () => {
      if (cancelled) {
        return;
      }
      if (document.visibilityState === 'visible') {
        clearTimer();
        if (!pumping) {
          void pump();
        }
      } else {
        clearTimer();
      }
    };

    document.addEventListener('visibilitychange', onVisibility);
    void pump();
    return () => {
      cancelled = true;
      generation.current += 1;
      clearTimer();
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [readPage, props.runId, props.stage.stageRunId, readEpoch]);

  const text = useMemo(() => entries.map(logLine).join('\n'), [entries]);

  const copyLogs = useCallback(async () => {
    try {
      await navigator.clipboard.writeText(text);
    } catch {
      // Clipboard access can be refused; the transcript stays selectable in the pre below.
    }
  }, [text]);

  const downloadLogs = useCallback(() => {
    const blob = new Blob([text], { type: 'text/plain;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = `${props.stage.stageKey}.log`;
    anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 0);
  }, [props.stage.stageKey, text]);

  return (
    <Modal
      title={`${t('pipelines.logs')} · ${props.stage.stageKey}`}
      open
      onCancel={props.onClose}
      footer={<Button onClick={props.onClose}>{t('common.close')}</Button>}
      width={900}
    >
      <InlineFailures failures={[readFailure]} onRetry={() => setReadEpoch((value) => value + 1)} />
      {props.scriptStage ? <Alert type="info" title={t('pipelines.noScriptOutput')} /> : null}
      {truncated ? <Alert type="warning" title={t('common.truncated')} /> : null}
      {dropped > 0 ? (
        <Alert type="warning" title={t('pipelines.logs.tailTruncated', { count: dropped })} />
      ) : null}
      {/* A transcript can be a few thousand lines; an unbounded <pre> pushes the close button off screen
          and makes the page itself the scroll container. The toolbar is what makes a long log usable. */}
      <Space size={8} wrap style={{ marginBottom: 'var(--lp-space-2)' }}>
        <Button size="small" onClick={() => void copyLogs()}>
          {t('common.copy')}
        </Button>
        <Button size="small" onClick={() => downloadLogs()}>
          {t('common.download')}
        </Button>
      </Space>
      <pre style={{ maxHeight: 420, overflow: 'auto', whiteSpace: 'pre-wrap' }}>{text}</pre>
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
  const onReadFailureRef = useRef(props.report('pipeline-manifest'));
  onReadFailureRef.current = props.report('pipeline-manifest');
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
  const [entries, setEntries] = useState<PipelineManifestEntry[]>([]);
  const [loading, setLoading] = useState(true);
  const load = useCallback(async () => {
    setLoading(true);
    const answer = await getPipelineManifest(props.runId, props.artifact.id, undefined, 200);
    setLoading(false);
    if (isFailure(answer)) {
      setReadFailure(answer);
      onReadFailureRef.current(escalatedFailure([answer]));
      return;
    }
    setReadFailure(null);
    onReadFailureRef.current(null);
    setEntries(answer.entries);
  }, [props.runId, props.artifact.id]);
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
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      <Table
        rowKey="name"
        loading={loading}
        dataSource={entries}
        columns={[
          { title: t('common.name'), dataIndex: 'name' },
          { title: t('pipelines.field.kindLabel'), dataIndex: 'kind' },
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
