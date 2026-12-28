// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  isFailure,
  listAiModels,
  type AiConfigView,
  type AiModelView,
  type Failure,
} from '../../api/api';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReport } from '../../components/FailureReporter';
import { t } from '../../i18n/i18n';
import { DEFAULT_MODEL } from './aiChatModel';

/** The chat's model catalogue, its default selection and the grouped picker options. */
export function useAiChatModels(config: AiConfigView | null) {
  const onReadFailure = useReport('ai-chat-models');
  const [models, setModels] = useState<AiModelView[]>([]);
  const [modelsLoading, setModelsLoading] = useState(true);
  const [modelsFailure, setModelsFailure] = useState<Failure | null>(null);
  const [selectedModel, setSelectedModel] = useState<string>();

  // "Deployment defaults" no longer exist as a source: the fallback entry only names legacy
  // tenant variables; anything else has no chat-available config to fall back to.
  const fallback = config?.chatAvailable === true && config?.source === 'LEGACY';
  const providerConfigured = config?.source === 'PROVIDER' && config.chatAvailable === true;
  const usableModels = useMemo(
    () => models.filter((model) => model.usable && model.enabled && model.providerEnabled),
    [models],
  );
  const selectionReady = fallback
    ? selectedModel === DEFAULT_MODEL
    : selectedModel !== undefined && usableModels.some((model) => model.id === selectedModel);

  const loadModels = useCallback(async () => {
    setModelsLoading(true);
    const answer = await listAiModels(undefined, 'CHAT');
    if (isFailure(answer)) {
      setModelsFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setModels(answer);
      setModelsFailure(null);
      onReadFailure(null);
    }
    setModelsLoading(false);
  }, [onReadFailure]); // stable wrapper; the shell's reporter identity is not a data dependency

  useEffect(() => {
    void loadModels();
  }, [loadModels]);

  useEffect(() => {
    if (selectedModel === undefined) {
      if (fallback) {
        setSelectedModel(DEFAULT_MODEL);
        return;
      }
      const preferred =
        usableModels.find((model) => model.id === config?.modelId) ??
        usableModels.find((model) => model.isDefault) ??
        usableModels[0];
      if (preferred !== undefined) {
        setSelectedModel(preferred.id);
      }
      return;
    }
    if (usableModels.length > 0 && !usableModels.some((model) => model.id === selectedModel)) {
      const preferred =
        usableModels.find((model) => model.id === config?.modelId) ??
        usableModels.find((model) => model.isDefault) ??
        usableModels[0];
      setSelectedModel(preferred?.id);
    }
  }, [fallback, config?.modelId, selectedModel, usableModels]);

  const groups = useMemo(() => {
    const byProvider = new Map<string, AiModelView[]>();
    for (const model of usableModels) {
      const group = byProvider.get(model.providerName) ?? [];
      group.push(model);
      byProvider.set(model.providerName, group);
    }
    return [...byProvider.entries()].map(([provider, options]) => ({
      label: provider,
      options: options.map((model) => ({
        value: model.id,
        label: `${model.displayName}${model.isDefault ? ` · ${t('ai.models.default')}` : ''}`,
      })),
    }));
  }, [usableModels]);

  const modelOptions = [
    ...(fallback
      ? [
          {
            value: DEFAULT_MODEL,
            label: t('ai.chat.defaultWithSource', {
              source: t('ai.source.LEGACY'),
            }),
          },
        ]
      : []),
    ...groups,
  ];

  const currentModelLabel =
    selectedModel === DEFAULT_MODEL
      ? t('ai.chat.defaultWithSource', { source: t('ai.source.LEGACY') })
      : usableModels.find((model) => model.id === selectedModel)?.displayName;

  const explicitNoModel =
    !fallback &&
    !providerConfigured &&
    !modelsLoading &&
    usableModels.length === 0 &&
    config !== null;

  return {
    modelsLoading,
    modelsFailure,
    selectedModel,
    setSelectedModel,
    modelOptions,
    currentModelLabel,
    explicitNoModel,
    selectionReady,
    loadModels,
  };
}
