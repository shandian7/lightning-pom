// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Form } from 'antd';
import {
  DEFAULT_PAGE_SIZE,
  checkAiProvider,
  createAiModel,
  createAiProvider,
  isFailure,
  listAiModels,
  listAiProviders,
  putAiCredential,
  putAiPreference,
  sortAiModels,
  sortAiProviders,
  updateAiModel,
  updateAiProvider,
  type AiCheckView,
  type AiModelType,
  type AiModelView,
  type AiProviderView,
  type Failure,
  type Page,
  unreachableFailure,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { useReadFailure } from '../../hooks/useReadFailure';
import type { InputRef } from 'antd/es/input';
import { t } from '../../i18n/i18n';
import {
  modelBody,
  providerBody,
  sortedProviders,
  type ModelForm,
  type ProviderForm,
} from './aiModelsForm';
import { type ModelPreset, modelPresets, providerPreset, providerNameKey } from './presets';

/**
 * State and operations for the AI model settings screen.
 *
 * <p>The screen used to hold nineteen `useState` calls and all of its handlers in a 1,200-line component.
 * Keeping them in a hook gives the view a small render surface while preserving every operation and its
 * reload/failure ordering.
 */
export function useAiModels(props: {
  platformAdmin: boolean;
  canManageTenantModels: boolean;
  onChanged: () => Promise<void>;
}) {
  const onReadFailure = useReport('ai-models-read');
  const onWriteFailure = useReport('ai-models-write');
  const [providers, setProviders] = useState<AiProviderView[]>([]);
  const [models, setModels] = useState<AiModelView[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [search, setSearch] = useState('');
  const [loading, setLoading] = useState(true);
  const [readFailure, setReadFailure] = useReadFailure();
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [credentialKey, setCredentialKey] = useState('');
  const [check, setCheck] = useState<AiCheckView | null>(null);
  const [providerEditor, setProviderEditor] = useState<AiProviderView | null | undefined>(
    undefined,
  );
  const [modelEditor, setModelEditor] = useState<AiModelView | null | undefined>(undefined);
  const [modalError, setModalError] = useState<Failure | null>(null);
  // The candidate a create dialog was opened for; consumed once by the form's initial values.
  const [modelSeed, setModelSeed] = useState<ModelPreset | undefined>(undefined);
  const [modelTypeFilter, setModelTypeFilter] = useState<AiModelType | null>(null);
  const [providerForm] = Form.useForm<ProviderForm>();
  const [modelForm] = Form.useForm<ModelForm>();
  // The preset picker only drives the create dialog; editing keeps the stored row untouched.
  const presetChoice = Form.useWatch('presetCode', providerForm);
  const [pageNo, setPageNo] = useState(1);
  const [pageSize, setPageSize] = useState(DEFAULT_PAGE_SIZE);
  // Chrome re-injects a learned value (the signed-in account) into this field *after* mount,
  // later than React's first paint - and `autoComplete="off"` alone does not stop it on a page
  // Chrome once classified as a login surface. One forced clear after mount removes it; the
  // field's own name/off attributes keep it out of future learning.
  const providerSearchRef = useRef<InputRef>(null);
  // The filter is read-only until focused: no autofill manager writes into a read-only field,
  // and the value unlocks the moment the user clicks or tabs to it.
  const [searchEditable, setSearchEditable] = useState(false);
  useLayoutEffect(() => {
    const input = providerSearchRef.current?.input as HTMLInputElement | undefined;
    if (input !== undefined && input.value !== '') {
      input.value = '';
    }
  }, []);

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
    if (!props.platformAdmin || selected === null) {
      return [];
    }
    return modelPresets(selected.providerCode).filter(
      (preset) =>
        !configuredNames.has(preset.modelName) &&
        (modelTypeFilter === null || preset.modelType === modelTypeFilter),
    );
  }, [props.platformAdmin, selected, configuredNames, modelTypeFilter]);

  useEffect(() => {
    setPageNo(1);
    setCheck(null);
    setCredentialKey('');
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

  const runWrite = useCallback(
    async (
      key: string,
      action: () => Promise<unknown | Failure>,
      onFailure?: (failure: Failure) => void,
    ) => {
      setBusy(key);
      setWriteFailure(null);
      // A rejected write call is the same fact as an unanswered fetch: it must surface as a
      // sentence in the dialog it was started from, never as an unhandled rejection.
      const answer = await action().catch((error: unknown) => unreachableFailure(error));
      setBusy(null);
      if (isFailure(answer)) {
        setWriteFailure(answer);
        onFailure?.(answer);
        onWriteFailure(answer);
        return false;
      }
      onWriteFailure(null);
      setNotice(t('ai.models.saved'));
      await reload();
      await props.onChanged();
      return true;
    },
    [onWriteFailure, props.onChanged, reload],
  );

  const moveProvider = async (provider: AiProviderView, delta: -1 | 1) => {
    const index = sorted.findIndex((item) => item.id === provider.id);
    const target = index + delta;
    if (index < 0 || target < 0 || target >= sorted.length) {
      return;
    }
    const ids = sorted.map((item) => item.id);
    const a = ids[index] as string;
    const b = ids[target] as string;
    ids[index] = b;
    ids[target] = a;
    await runWrite(`provider-order:${provider.id}`, () => sortAiProviders(ids));
  };

  const moveModel = useCallback(
    async (model: AiModelView, delta: -1 | 1) => {
      const index = providerModels.findIndex((item) => item.id === model.id);
      const target = index + delta;
      if (index < 0 || target < 0 || target >= providerModels.length) {
        return;
      }
      const ids = providerModels.map((item) => item.id);
      const a = ids[index] as string;
      const b = ids[target] as string;
      ids[index] = b;
      ids[target] = a;
      await runWrite(`model-order:${model.id}`, () => sortAiModels(model.providerId, ids));
    },
    [providerModels, runWrite],
  );

  const toggleProvider = async (provider: AiProviderView, enabled: boolean) => {
    await runWrite(`provider-enabled:${provider.id}`, () =>
      updateAiProvider(provider.id, {
        providerCode: provider.providerCode,
        name: provider.name,
        logoKey: provider.logoKey,
        baseUrl: provider.baseUrl,
        capabilities: provider.capabilities,
        sortOrder: provider.sortOrder,
        enabled,
      }),
    );
  };

  const togglePlatformModel = useCallback(
    async (model: AiModelView, enabled: boolean) => {
      await runWrite(`model-enabled:${model.id}`, () =>
        updateAiModel(model.id, {
          providerId: model.providerId,
          modelType: model.modelType,
          modelName: model.modelName,
          displayName: model.displayName,
          defaultParams: model.defaultParams,
          extData: model.extData,
          sortOrder: model.sortOrder,
          enabled,
        }),
      );
    },
    [runWrite],
  );

  const changePreference = useCallback(
    async (model: AiModelView, patch: { enabled?: boolean; isDefault?: boolean }) => {
      await runWrite(`preference:${model.id}`, () => putAiPreference(model.id, patch));
    },
    [runWrite],
  );

  const saveCredential = async () => {
    if (selected === null) {
      return;
    }
    if (credentialKey.trim() === '') {
      if (selected.hasCredential) {
        setNotice(t('ai.models.apiKeyUnchanged'));
        return;
      }
      setWriteFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'ai.models.apiKeyNeed' },
      });
      return;
    }
    const saved = await runWrite(`credential:${selected.id}`, () =>
      putAiCredential(selected.id, credentialKey),
    );
    if (saved) {
      setCredentialKey('');
    }
  };

  const testCredential = async () => {
    if (selected === null) {
      return;
    }
    setBusy('check');
    setWriteFailure(null);
    const answer = await checkAiProvider(
      selected.id,
      credentialKey.trim() === '' ? undefined : credentialKey,
    );
    setBusy(null);
    if (isFailure(answer)) {
      setWriteFailure(answer);
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setCheck(answer);
  };

  const openProvider = (provider: AiProviderView | null) => {
    setProviderEditor(provider);
    setModalError(null);
  };

  /** A preset fills the identity fields; everything it filled stays editable before saving. */
  const applyPreset = (code: string | undefined) => {
    const preset = code ? providerPreset(code) : null;
    if (preset === null) {
      providerForm.setFieldsValue({ presetCode: code ?? '' });
      return;
    }
    const nameKey = providerNameKey(preset.code);
    providerForm.setFieldsValue({
      presetCode: preset.code,
      providerCode: preset.code,
      name: nameKey === null ? preset.code : t(nameKey),
      baseUrl: preset.baseUrl,
      capabilities: preset.capabilities,
    });
  };

  const submitProvider = async () => {
    const values = await providerForm.validateFields();
    if (providerEditor === undefined) {
      return;
    }
    const body = providerBody(values);
    const editing = providerEditor;
    const ok = await runWrite(
      'provider-save',
      () => (editing === null ? createAiProvider(body) : updateAiProvider(editing.id, body)),
      setModalError,
    );
    if (ok) {
      setProviderEditor(undefined);
    }
  };

  const openModel = useCallback((model: AiModelView | null, preset?: ModelPreset) => {
    setModelEditor(model);
    setModelSeed(preset);
    setModalError(null);
  }, []);

  const submitModel = async () => {
    if (selected === null) {
      return;
    }
    const values = await modelForm.validateFields();
    if (modelEditor === undefined) {
      return;
    }
    const editing = modelEditor;
    const body = modelBody(values, editing ?? undefined);
    const ok = await runWrite(
      'model-save',
      () => (editing === null ? createAiModel(body) : updateAiModel(editing.id, body)),
      setModalError,
    );
    if (ok) {
      setModelEditor(undefined);
    }
  };

  return {
    providers,
    models,
    selectedId,
    setSelectedId,
    search,
    setSearch,
    loading,
    readFailure,
    writeFailure,
    setWriteFailure,
    busy,
    notice,
    setNotice,
    credentialKey,
    setCredentialKey,
    check,
    providerEditor,
    setProviderEditor,
    modelEditor,
    setModelEditor,
    modalError,
    setModalError,
    modelSeed,
    modelTypeFilter,
    setModelTypeFilter,
    providerForm,
    modelForm,
    presetChoice,
    pageNo,
    setPageNo,
    pageSize,
    setPageSize,
    providerSearchRef,
    searchEditable,
    setSearchEditable,
    sorted,
    filteredProviders,
    selected,
    providerModels,
    candidatePresets,
    page,
    reload,
    runWrite,
    moveProvider,
    moveModel,
    toggleProvider,
    togglePlatformModel,
    changePreference,
    saveCredential,
    testCredential,
    openProvider,
    applyPreset,
    submitProvider,
    openModel,
    submitModel,
  };
}
