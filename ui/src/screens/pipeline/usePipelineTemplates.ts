// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useRef, useState } from 'react';
import {
  DEFAULT_PAGE_SIZE,
  deletePipelineTemplate,
  getPipelineTemplate,
  instantiatePipelineTemplate,
  isFailure,
  listAgents,
  listAlertChannels,
  listAssets,
  listBuildConfigs,
  listMembers,
  listPipelines,
  listPipelineTemplates,
  listScripts,
  type Failure,
  type Page,
  type PipelineTemplatePortableView,
  type PipelineTemplateResourceBinding,
  type PipelineTemplateSummaryView,
  type PipelineTemplateView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useLiveRefresh } from '../../hooks/useLiveRefresh';
import { EMPTY_CATALOG, bindingSlots, type BindingCatalog } from './templateBindings';
import {
  IDLE_INSTANTIATE,
  openedInstantiate,
  parseParameterObject,
  withoutFailure,
  type InstantiateForm,
} from './templateState';

/**
 * The templates catalogue's reads, writes and dialog state. The component renders the table and the
 * dialogs over this model; the binding catalogues are read once per mount alongside the page.
 */
export function usePipelineTemplates(onOpenDefinition: (id: string) => void) {
  const onReadFailure = useReport('pipeline-templates-read');
  const onWriteFailure = useReport('pipeline-templates-write');
  const [readFailures, setReadFailures] = useState<{ list?: Failure; template?: Failure }>({});
  const retryOpenRef = useRef<(() => void) | null>(null);
  const [page, setPage] = useState<Page<PipelineTemplateSummaryView> | null>(null);
  const [paging, setPaging] = useState({ current: 1, size: DEFAULT_PAGE_SIZE });
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineTemplateView | 'new' | null>(null);
  const [portable, setPortable] = useState<PipelineTemplatePortableView | null>(null);
  const [instantiateForm, setInstantiateForm] = useState<InstantiateForm>(IDLE_INSTANTIATE);
  const [sharing, setSharing] = useState<PipelineTemplateSummaryView | null>(null);
  // The catalogues behind the binding slots; each read degrades to an empty picker on its own.
  const [bindingCatalog, setBindingCatalog] = useState<BindingCatalog>(EMPTY_CATALOG);
  const [busy, setBusy] = useState<string | null>(null);

  const setCurrent = useCallback((current: number) => {
    setPaging((state) => ({ ...state, current }));
  }, []);
  const setSize = useCallback((size: number) => {
    setPaging((state) => ({ ...state, size }));
  }, []);
  const patchInstantiate = useCallback((patch: Partial<InstantiateForm>) => {
    setInstantiateForm((state) => ({ ...state, ...patch }));
  }, []);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineTemplates(paging.current, paging.size, name || undefined);
    if (isFailure(answer)) {
      setReadFailures((current) => ({ ...current, list: answer }));
      onReadFailure(escalatedFailure([answer]));
    } else {
      setReadFailures((current) => withoutFailure(current, 'list'));
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [paging, name, onReadFailure]);

  const { refresh, lastReadAt, stale } = useLiveRefresh(reload);

  useEffect(() => {
    let alive = true;
    void Promise.all([
      listBuildConfigs(1, 200),
      listScripts(1, 200),
      listAgents(1, 200),
      listAlertChannels(1, 200),
      listAssets(1, 200),
      listMembers(1, 200),
      listPipelines(1, 200),
    ]).then(([builds, scripts, agents, channels, assets, members, pipelines]) => {
      if (!alive) return;
      setBindingCatalog({
        builds: isFailure(builds) ? [] : builds.records,
        scripts: isFailure(scripts) ? [] : scripts.records,
        agents: isFailure(agents) ? [] : agents.records,
        channels: isFailure(channels) ? [] : channels.records,
        assets: isFailure(assets) ? [] : assets.records,
        members: isFailure(members) ? [] : members.records,
        membersFailed: isFailure(members),
        pipelines: isFailure(pipelines) ? [] : pipelines.records,
      });
    });
    return () => {
      alive = false;
    };
  }, []);

  // refresh's identity is stable across a filter or page change; those parameters change the request, so
  // they stand in as the effect's signal.
  useEffect(() => {
    void refresh();
  }, [refresh, paging, name]);

  const remove = useCallback(
    async (id: string) => {
      setBusy(id);
      const answer = await deletePipelineTemplate(id);
      setBusy(null);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      void refresh();
    },
    [onWriteFailure, refresh],
  );

  const openTemplate = useCallback(
    async (row: PipelineTemplateSummaryView) => {
      const answer = await getPipelineTemplate(row.id);
      if (isFailure(answer)) {
        retryOpenRef.current = () => void openTemplate(row);
        setReadFailures((current) => ({ ...current, template: answer }));
        onReadFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailures((current) => withoutFailure(current, 'template'));
      onReadFailure(null);
      if (row.shared) setPortable(answer as PipelineTemplatePortableView);
      else setEditor(answer as PipelineTemplateView);
    },
    [onReadFailure],
  );

  const openInstantiate = useCallback(
    async (row: PipelineTemplateSummaryView) => {
      setInstantiateForm(openedInstantiate(row));
      if (!row.shared) return;
      setBusy(row.id);
      const answer = await getPipelineTemplate(row.id);
      setBusy(null);
      if (isFailure(answer)) {
        setInstantiateForm((current) => ({ ...current, target: null }));
        retryOpenRef.current = () => void openInstantiate(row);
        setReadFailures((current) => ({ ...current, template: answer }));
        onReadFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailures((current) => withoutFailure(current, 'template'));
      onReadFailure(null);
      setInstantiateForm((current) => ({
        ...current,
        portable: answer as PipelineTemplatePortableView,
      }));
    },
    [onReadFailure],
  );

  const instantiate = async () => {
    const current = instantiateForm;
    if (!current.target) return;
    const slots = bindingSlots(current.portable);
    const missing = slots.filter((slot) => !current.bindingValues[slot.placeholder]?.trim());
    if (missing.length > 0) {
      patchInstantiate({ formError: t('pipelines.templates.bindingRequired') });
      return;
    }
    const parameterValues = parseParameterObject(current.parameterJson);
    if (parameterValues === null) {
      patchInstantiate({ formError: t('pipelines.templates.parametersInvalid') });
      return;
    }
    const resourceBindings: PipelineTemplateResourceBinding[] = slots.map((slot) => ({
      ...slot,
      resourceId: (current.bindingValues[slot.placeholder] ?? '').trim(),
    }));
    setBusy(current.target.id);
    const answer = await instantiatePipelineTemplate(
      current.target.id,
      current.instanceName,
      true,
      resourceBindings,
      parameterValues,
    );
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setInstantiateForm(IDLE_INSTANTIATE);
    onOpenDefinition(answer.id);
  };

  const retryAll = () => {
    retryOpenRef.current?.();
    void refresh();
  };

  const closeInstantiate = () => setInstantiateForm(IDLE_INSTANTIATE);

  return {
    readFailures,
    page,
    current: paging.current,
    size: paging.size,
    name,
    loading,
    editor,
    setEditor,
    portable,
    setPortable,
    instantiating: instantiateForm.target,
    closeInstantiate,
    instantiatingPortable: instantiateForm.portable,
    instanceName: instantiateForm.instanceName,
    bindingValues: instantiateForm.bindingValues,
    parameterJson: instantiateForm.parameterJson,
    formError: instantiateForm.formError,
    patchInstantiate,
    sharing,
    setSharing,
    bindingCatalog,
    busy,
    refresh,
    lastReadAt,
    stale,
    remove,
    openTemplate,
    openInstantiate,
    instantiate,
    retryAll,
    setCurrent,
    setSize,
    setName,
  };
}

export type PipelineTemplatesModel = ReturnType<typeof usePipelineTemplates>;
