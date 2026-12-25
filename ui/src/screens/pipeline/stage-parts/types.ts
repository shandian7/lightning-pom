// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type {
  Agent,
  AlertChannelView,
  AssetView,
  BuildConfigView,
  Member,
  PipelineDefinitionSummaryView,
  PipelineStageWrite,
  ScriptView,
} from '../../../api/api';

export type References = {
  builds: BuildConfigView[];
  scripts: ScriptView[];
  agents: Agent[];
  channels: AlertChannelView[];
  /** Approver candidates. A failed member read is carried rather than thrown: it dims this picker only,
   *  while a hard failure here would take the build/script pickers down with it. */
  members: Member[];
  membersFailed: boolean;
  pipelines: PipelineDefinitionSummaryView[];
  assets: AssetView[];
};

export type PatchStage = (patch: Partial<PipelineStageWrite>) => void;
