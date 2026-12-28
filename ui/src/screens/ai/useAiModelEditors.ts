// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useState } from 'react';
import { Form } from 'antd';
import {
  createAiModel,
  createAiProvider,
  isFailure,
  putAiPreference,
  sortAiModels,
  sortAiProviders,
  updateAiModel,
  updateAiProvider,
  type AiModelView,
  type AiProviderView,
  type Failure,
  unreachableFailure,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { t } from '../../i18n/i18n';
import {
  modelBody,
  modelEnabledBody,
  presetFormValues,
  providerBody,
  providerEnabledBody,
  reorderedIds,
  type ModelForm,
  type ProviderForm,
} from './aiModelsForm';
import type { ModelPreset } from './presets';
import { useAiModelCredential } from './useAiModelCredential';
import { useProviderSearchGuard } from './useProviderSearchGuard';

/** Dialog state, credential actions and every write operation of the AI model settings screen. */
export function useAiModelEditors(options: {
  selectedId: string | null;
  selected: AiProviderView | null;
  sorted: AiProviderView[];
  providerModels: AiModelView[];
  onChanged: () => Promise<void>;
  reload: () => Promise<void>;
}) {
  const { selectedId, selected, sorted, providerModels, onChanged, reload } = options;
  const onWriteFailure = useReport('ai-models-write');
  const [writeFailure, setWriteFailure] = useState<Failure | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [providerEditor, setProviderEditor] = useState<AiProviderView | null | undefined>(
    undefined,
  );
  const [modelEditor, setModelEditor] = useState<AiModelView | null | undefined>(undefined);
  const [modalError, setModalError] = useState<Failure | null>(null);
  // The candidate a create dialog was opened for; consumed once by the form's initial values.
  const [modelSeed, setModelSeed] = useState<ModelPreset | undefined>(undefined);
  const [providerForm] = Form.useForm<ProviderForm>();
  const [modelForm] = Form.useForm<ModelForm>();
  // The preset picker only drives the create dialog; editing keeps the stored row untouched.
  const presetChoice = Form.useWatch('presetCode', providerForm);
  const { providerSearchRef, searchEditable, setSearchEditable } = useProviderSearchGuard();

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
      await onChanged();
      return true;
    },
    [onWriteFailure, onChanged, reload],
  );

  const { credentialKey, setCredentialKey, check, saveCredential, testCredential } =
    useAiModelCredential({
      selectedId,
      selected,
      runWrite,
      onWriteFailure,
      setWriteFailure,
      setBusy,
      setNotice,
    });

  const moveProvider = async (provider: AiProviderView, delta: -1 | 1) => {
    const index = sorted.findIndex((item) => item.id === provider.id);
    const target = index + delta;
    if (index < 0 || target < 0 || target >= sorted.length) {
      return;
    }
    await runWrite(`provider-order:${provider.id}`, () =>
      sortAiProviders(reorderedIds(sorted, index, target)),
    );
  };

  const moveModel = useCallback(
    async (model: AiModelView, delta: -1 | 1) => {
      const index = providerModels.findIndex((item) => item.id === model.id);
      const target = index + delta;
      if (index < 0 || target < 0 || target >= providerModels.length) {
        return;
      }
      await runWrite(`model-order:${model.id}`, () =>
        sortAiModels(model.providerId, reorderedIds(providerModels, index, target)),
      );
    },
    [providerModels, runWrite],
  );

  const toggleProvider = async (provider: AiProviderView, enabled: boolean) => {
    await runWrite(`provider-enabled:${provider.id}`, () =>
      updateAiProvider(provider.id, providerEnabledBody(provider, enabled)),
    );
  };

  const togglePlatformModel = useCallback(
    async (model: AiModelView, enabled: boolean) => {
      await runWrite(`model-enabled:${model.id}`, () =>
        updateAiModel(model.id, modelEnabledBody(model, enabled)),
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

  const openProvider = (provider: AiProviderView | null) => {
    setProviderEditor(provider);
    setModalError(null);
  };

  /** A preset fills the identity fields; everything it filled stays editable before saving. */
  const applyPreset = (code: string | undefined) => {
    providerForm.setFieldsValue(presetFormValues(code));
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
    providerForm,
    modelForm,
    presetChoice,
    providerSearchRef,
    searchEditable,
    setSearchEditable,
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
