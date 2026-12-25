// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Collapse, Empty, Timeline } from 'antd';
import { useMemo } from 'react';
import type { PipelineStageView } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import {
  StageTimelineItem,
  type ApprovalDecision,
  type StageDefinitionMap,
} from './StageTimelineItem';

export type { ApprovalDecision, StageDefinitionMap } from './StageTimelineItem';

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
              <StageTimelineItem
                stage={stage}
                definition={definition}
                definitionByKey={definitionByKey}
                retryingStage={retryingStage}
                onShowLogs={onShowLogs}
                onRetry={onRetry}
                onOpenDecision={onOpenDecision}
              />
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
      <h3 className="lp-section-title">{t('pipelines.timeline')}</h3>
      {timeline.length ? <Timeline items={timeline} /> : <Empty />}
    </>
  );
}
