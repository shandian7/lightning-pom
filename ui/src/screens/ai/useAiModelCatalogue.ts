// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  isFailure,
  listAiModels,
  listAiProviders,
  type AiModelType,
  type AiModelView,
  type AiProviderView,
  type Failure,
  type Page,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReadFailure } from '../../hooks/useReadFailure';
import { sortedProviders } from './aiModelsForm';
import { modelPresets } from './presets';

/** Reads, selection, filtering and pagination of the AI model settings screen. */
export function useAiModelCatalogue(options: { platformAdmin: boolean }) {
  const onReadFailure = useReport('ai-models-read');
  const [providers, setProviders] = useState<AiProviderView[]>([]);
  const [models, setModels] = useState<AiModelView[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(true);
  const [readFailure, setReadFailure] = useReadFailure();
  const [modelTypeFilter, setModelTypeFilter] = useState<AiModelType | null>(null);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);

  const reload = useCallback(async () => {
    setLoading(true);
    const [providerAnswer, modelAnswer] = await Promise.all([listAiProviders(), listAiModels()]);
    const failures = [providerAnswer, modelAnswer].filter(isFailure);
    if (failures.length > 0) {
      const failure = failures[0] as Failure;
      setReadFailure(failure);
      onReadFailure(escalatedFailure(failures));
    } else {
      const nextProviders = providerAnswer as AiProviderView[];
      const nextModels = modelAnswer as AiModelView[];
      setProviders(nextProviders);
      setModels(nextModels);
      setReadFailure(null);
      onReadFailure(null);
      setSelectedId((current) =>
        current !== null && nextProviders.some((provider) => provider.id === current)
          ? current
          : (sortedProviders(nextProviders)[0]?.id ?? null),
      );
    }
    setLoading(false);
  }, [onReadFailure, setReadFailure]);

  useEffect(() => {
    void reload();
  }, [reload]);

  const sorted = useMemo(() => sortedProviders(providers), [providers]);
  const filteredProviders = useMemo(() => {
    const needle = search.trim().toLowerCase();
    if (needle === '') {
      return sorted;
    }
    return sorted.filter((provider) =>
      `${provider.name} ${provider.providerCode} ${provider.baseUrl}`
        .toLowerCase()
        .includes(needle),
    );
  }, [search, sorted]);
  const selected = sorted.find((provider) => provider.id === selectedId) ?? null;
  const providerModels = useMemo(
    () =>
      models
        .filter((model) => model.providerId === selectedId)
        .sort((a, b) => a.sortOrder - b.sortOrder || a.displayName.localeCompare(b.displayName)),
    [models, selectedId],
  );
  // The preset catalogue for the selected provider, minus what is already filed. Empty for custom
  // providers and for Ollama-style local endpoints, whose models are only known after they run.
  const configuredNames = useMemo(
    () => new Set(providerModels.map((model) => model.modelName)),
    [providerModels],
  );
  const candidatePresets = useMemo(() => {
    if (!options.platformAdmin || selected === null) {
      return [];
    }
    return modelPresets(selected.providerCode).filter(
      (preset) =>
        !configuredNames.has(preset.modelName) &&
        (modelTypeFilter === null || preset.modelType === modelTypeFilter),
    );
  }, [options.platformAdmin, selected, configuredNames, modelTypeFilter]);

  useEffect(() => {
    setPageNo(1);
  }, [selectedId]);

  const page = useMemo<Page<AiModelView>>(() => {
    const pages = Math.max(1, Math.ceil(providerModels.length / pageSize));
    const current = Math.min(pageNo, pages);
    return {
      records: providerModels.slice((current - 1) * pageSize, current * pageSize),
      total: providerModels.length,
      size: pageSize,
      current,
      pages: providerModels.length === 0 ? 0 : pages,
    };
  }, [pageNo, pageSize, providerModels]);

  return {
    providers,
    models,
    selectedId,
    setSelectedId,
    search,
    setSearch,
    loading,
    readFailure,
    modelTypeFilter,
    setModelTypeFilter,
    pageNo,
    setPageNo,
    pageSize,
    setPageSize,
    sorted,
    filteredProviders,
    selected,
    providerModels,
    candidatePresets,
    page,
    reload,
  };
}
