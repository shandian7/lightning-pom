// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useAiModelCatalogue } from './useAiModelCatalogue';
import { useAiModelEditors } from './useAiModelEditors';

/**
 * State and operations for the AI model settings screen.
 *
 * <p>The screen used to hold nineteen `useState` calls and all of its handlers in a 1,200-line component.
 * The read/derive half lives in `useAiModelCatalogue` and the dialog/write half in `useAiModelEditors`,
 * so the view keeps a small render surface without changing any operation or its reload/failure ordering.
 */
export function useAiModels(props: {
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  onChanged: () => Promise<void>;
}) {
  const catalogue = useAiModelCatalogue({ platformAdmin: props.platformAdmin });
  const editors = useAiModelEditors({
    selectedId: catalogue.selectedId,
    selected: catalogue.selected,
    sorted: catalogue.sorted,
    providerModels: catalogue.providerModels,
    onChanged: props.onChanged,
    reload: catalogue.reload,
  });
  return {
    ...catalogue,
    ...editors,
  };
}

export type AiModelsModel = ReturnType<typeof useAiModels>;
