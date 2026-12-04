import { Button, Collapse, Empty, Space, Tag, Timeline, Typography } from 'antd';
import { useMemo } from 'react';
import type { PipelineDefinitionSnapshot, PipelineStageView } from '../../../api/api';
import { Can } from '../../../permissions/PermissionProvider';
import { t } from '../../../i18n/i18n';
import { when } from '../../../utils/time';
import {
  approvalDecisionKey,
  approvalStatusKey,
  cancelOutcomeKey,
  notificationStatusKey,
  runStatusKey,
  statusColor,
} from '../i18n/labels';
import { instanceLabel, RETRYABLE_STAGE_STATUSES } from './runModel';

export type ApprovalDecision = { stage: PipelineStageView; approve: boolean };
export type StageDefinitionMap = Map<string, PipelineDefinitionSnapshot['stages'][number]>;

export function StagesSection(props: {
  stages: PipelineStageView[];
  definitionByKey: StageDefinitionMap;
  retryingStage: string | null;
  onShowLogs: (stage: PipelineStageView) => void;
  onRetry: (stage: PipelineStageView) => Promise<void>;
  onOpenDecision: (decision: ApprovalDecision) => void;
}) {
  const { stages, definitionByKey, retryingStage, onShowLogs, onRetry, onOpenDecision } = props;
  const stageByRunId = useMemo(
    () => new Map(stages.map((stage) => [stage.stageRunId, stage])),
    [stages],
  );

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
                  <Button size="small" onClick={() => onShowLogs(stage)}>
                    {t('pipelines.logs')}
                  </Button>
                  {RETRYABLE_STAGE_STATUSES.includes(stage.status) ? (
                    <Can action="RUN_PIPELINES">
                      <Button
                        size="small"
                        loading={retryingStage === stage.stageRunId}
                        disabled={retryingStage !== null && retryingStage !== stage.stageRunId}
                        onClick={() => void onRetry(stage)}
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
                            onClick={() => onOpenDecision({ stage, approve: true })}
                          >
                            {t('pipelines.approval.approve')}
                          </Button>
                          <Button danger onClick={() => onOpenDecision({ stage, approve: false })}>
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
    [stages, definitionByKey, retryingStage, onRetry, onShowLogs, onOpenDecision],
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

  return (
    <>
      <Typography.Title level={4}>{t('pipelines.timeline')}</Typography.Title>
      {timeline.length ? <Timeline items={timeline} /> : <Empty />}
    </>
  );
}
