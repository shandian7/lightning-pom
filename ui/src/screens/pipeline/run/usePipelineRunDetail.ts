// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useMemo, useState } from 'react';
import {
  approvePipelineStage,
  cancelPipelineRun,
  downloadPipelineArtifact,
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
  type PipelineManifestEntry,
  type PipelineRunView,
  type PipelineStageView,
} from '../../../api/api';
import { useReport } from '../../../components/FailureReporter';
import { escalatedFailure } from '../../../components/failurePolicy';
import { useLiveRefresh } from '../../../hooks/useLiveRefresh';
import { ACTIVE_RUN_STATUSES } from './runModel';
import type { ApprovalDecision } from './StagesSection';

/** Reads, live refresh and write actions of one pipeline run page. */
export function usePipelineRunDetail(runId: string, definitionId: string) {
  const onReadFailure = useReport('pipeline-run');
  const onWriteFailure = useReport('pipeline-write');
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
  const [approval, setApproval] = useState<{ decision: ApprovalDecision | null; comment: string }>({
    decision: null,
    comment: '',
  });
  const setDecision = useCallback(
    (decision: ApprovalDecision | null) => setApproval((current) => ({ ...current, decision })),
    [],
  );
  const setComment = useCallback(
    (comment: string) => setApproval((current) => ({ ...current, comment })),
    [],
  );
  const [busy, setBusy] = useState(false);
  /** The stage whose retry is in flight; the other retry buttons disable rather than spin. */
  const [retryingStage, setRetryingStage] = useState<string | null>(null);
  const definitionByKey = useMemo(
    () => new Map((run?.definitionSnapshot.stages ?? []).map((stage) => [stage.stageKey, stage])),
    [run?.definitionSnapshot.stages],
  );

  const reload = useCallback(async () => {
    setLoading(true);
    const runAnswer = await getPipelineRun(runId);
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
      listPipelineStages(runId),
      listPipelineArtifacts(runId),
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
  }, [runId, onReadFailure]);

  const currentStatus = run?.status ?? crossTenantRun?.status;
  const { refresh, lastReadAt, stale } = useLiveRefresh(reload, {
    active: currentStatus != null && ACTIVE_RUN_STATUSES.includes(currentStatus),
    subject: runId,
  });

  const inspectStage = (stageKey: string) => {
    const stage = stages.find((row) => row.stageKey === stageKey && row.rowRole === 'AGGREGATE');
    if (stage) setLogStage(stage);
  };

  const cancel = async () => {
    setBusy(true);
    const answer = await cancelPipelineRun(runId);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    void refresh();
  };

  const rerun = async () => {
    setBusy(true);
    const answer = await rerunPipeline(runId);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    window.location.hash = `#/pipelines/runs/${definitionId}/${answer.id}`;
  };

  const retryStage = useCallback(
    async (stage: PipelineStageView) => {
      // The spinner belongs to the stage being retried: a shared flag used to spin every retry button
      // on the screen at once, which said "all of these are running" about one click.
      setRetryingStage(stage.stageRunId);
      const answer = await retryPipelineStage(
        runId,
        stage.stageRunId,
        stage.parentStageRunId ? stage.instanceKey : undefined,
        stage.targetKey || undefined,
      );
      setRetryingStage(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [runId, refresh, onWriteFailure],
  );

  const openDecision = useCallback((next: ApprovalDecision) => {
    setApproval({ decision: next, comment: '' });
  }, []);

  const decide = async () => {
    if (!approval.decision) return;
    setBusy(true);
    const answer = approval.decision.approve
      ? await approvePipelineStage(runId, approval.decision.stage.stageRunId, approval.comment)
      : await rejectPipelineStage(runId, approval.decision.stage.stageRunId, approval.comment);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setApproval({ decision: null, comment: '' });
    void refresh();
  };

  const download = async (artifact: PipelineArtifactView, entry: PipelineManifestEntry) => {
    const answer = await downloadPipelineArtifact(runId, artifact.id, entry.name);
    if (isFailure(answer)) return onWriteFailure(answer);
    const url = URL.createObjectURL(answer.blob);
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.download = answer.filename;
    anchor.click();
    URL.revokeObjectURL(url);
  };

  return {
    readFailures,
    run,
    crossTenantRun,
    stages,
    artifacts,
    loading,
    logStage,
    setLogStage,
    manifest,
    setManifest,
    decision: approval.decision,
    setDecision,
    comment: approval.comment,
    setComment,
    busy,
    retryingStage,
    definitionByKey,
    refresh,
    lastReadAt,
    stale,
    inspectStage,
    cancel,
    rerun,
    retryStage,
    openDecision,
    decide,
    download,
  };
}
