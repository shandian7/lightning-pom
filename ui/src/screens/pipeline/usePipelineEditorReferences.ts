// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useState } from 'react';
import {
  isFailure,
  listAgents,
  listAlertChannels,
  listAssets,
  listBuildConfigs,
  listMembers,
  listPipelines,
  listPipelineTemplates,
  listScripts,
  type Agent,
  type AlertChannelView,
  type BuildConfigView,
  type Page,
  type PipelineTemplateSummaryView,
  type ScriptView,
} from '../../api/api';
import type { References } from './PipelineEditorParts';

const EMPTY_REFERENCES: References = {
  builds: [],
  scripts: [],
  agents: [],
  channels: [],
  members: [],
  membersFailed: false,
  pipelines: [],
  assets: [],
};

/** The editor's picker catalogues and its insertable templates; each read degrades on its own. */
export function usePipelineEditorReferences(options: { graphEditorEnabled: boolean }) {
  const [templates, setTemplates] = useState<PipelineTemplateSummaryView[]>([]);
  const [references, setReferences] = useState<References>(EMPTY_REFERENCES);

  useEffect(() => {
    let alive = true;
    void Promise.all([
      listBuildConfigs(1, 200),
      listScripts(1, 200),
      listAgents(1, 200),
      listAlertChannels(1, 200),
    ]).then(([builds, scripts, agents, channels]) => {
      if (!alive || ![builds, scripts, agents, channels].every((answer) => !isFailure(answer))) {
        return;
      }
      setReferences((current) => ({
        ...current,
        builds: (builds as Page<BuildConfigView>).records,
        scripts: (scripts as Page<ScriptView>).records,
        agents: (agents as Page<Agent>).records,
        channels: (channels as Page<AlertChannelView>).records,
      }));
    });
    return () => {
      alive = false;
    };
  }, []);

  useEffect(() => {
    if (!options.graphEditorEnabled) {
      return;
    }
    let alive = true;
    void listPipelineTemplates(1, 200).then((answer) => {
      if (alive && !isFailure(answer) && answer && Array.isArray(answer.records)) {
        setTemplates(answer.records.filter((template) => !template.shared));
      }
    });
    return () => {
      alive = false;
    };
  }, [options.graphEditorEnabled]);

  // The pickers that replaced hand-copied ids - approvers from the member roster, sub-pipelines and
  // secret refs from this tenant's own catalogues. Each read degrades on its own: a refused member list
  // dims only the approver picker instead of emptying every dropdown in the editor.
  useEffect(() => {
    let alive = true;
    void Promise.all([listMembers(1, 200), listPipelines(1, 200), listAssets(1, 200)]).then(
      ([membersAnswer, pipelinesAnswer, assetsAnswer]) => {
        if (!alive) return;
        setReferences((current) => ({
          ...current,
          members: isFailure(membersAnswer) ? [] : membersAnswer.records,
          membersFailed: isFailure(membersAnswer),
          pipelines: isFailure(pipelinesAnswer) ? [] : (pipelinesAnswer.records ?? []),
          assets: isFailure(assetsAnswer) ? [] : (assetsAnswer.records ?? []),
        }));
      },
    );
    return () => {
      alive = false;
    };
  }, []);

  return { templates, references };
}
