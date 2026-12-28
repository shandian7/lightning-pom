// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AiConfigView } from '../../api/api';
import { usePermissions } from '../../permissions/PermissionProvider';
import { useAiChatModels } from './useAiChatModels';
import { useAiChatSources } from './useAiChatSources';
import { useAiChatStream } from './useAiChatStream';

/** The chat's reads, stream lifecycle, selection and draft state; the view composes toolbar, log and composer. */
export function useAiChat(config: AiConfigView | null) {
  const permissions = usePermissions();
  const canUseMcp = permissions.can('USE_EXTERNAL_MCP');
  const canUseKb = permissions.can('USE_KB_SEARCH') || permissions.can('MANAGE_KB');
  const sources = useAiChatSources({ canUseMcp, canUseKb });
  const models = useAiChatModels(config);
  const stream = useAiChatStream({
    currentModelLabel: models.currentModelLabel,
    explicitNoModel: models.explicitNoModel,
    selectionReady: models.selectionReady,
    structured: sources.structured,
    selectedModel: models.selectedModel,
    selectedMcp: sources.selectedMcp,
    selectedDatasets: sources.selectedDatasets,
    kbSearch: sources.kbSearch,
  });

  const retryFailures = () => {
    stream.setChatFailure(null);
    if (models.modelsFailure !== null) {
      void models.loadModels();
    }
  };

  return {
    canUseMcp,
    canUseKb,
    ...sources,
    ...models,
    ...stream,
    retryFailures,
  };
}

export type AiChatModel = ReturnType<typeof useAiChat>;
