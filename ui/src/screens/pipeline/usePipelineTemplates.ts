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
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(DEFAULT_PAGE_SIZE);
  const [name, setName] = useState('');
  const [loading, setLoading] = useState(true);
  const [editor, setEditor] = useState<PipelineTemplateView | 'new' | null>(null);
  const [portable, setPortable] = useState<PipelineTemplatePortableView | null>(null);
  const [instantiating, setInstantiating] = useState<PipelineTemplateSummaryView | null>(null);
  const [instantiatingPortable, setInstantiatingPortable] =
    useState<PipelineTemplatePortableView | null>(null);
  const [sharing, setSharing] = useState<PipelineTemplateSummaryView | null>(null);
  const [instanceName, setInstanceName] = useState('');
  const [bindingValues, setBindingValues] = useState<Record<string, string>>({});
  // The catalogues behind the binding slots; each read degrades to an empty picker on its own.
  const [bindingCatalog, setBindingCatalog] = useState<BindingCatalog>(EMPTY_CATALOG);
  const [parameterJson, setParameterJson] = useState('{}');
  const [formError, setFormError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  const reload = useCallback(async () => {
    setLoading(true);
    const answer = await listPipelineTemplates(current, size, name || undefined);
    if (isFailure(answer)) {
      setReadFailures((current) => ({ ...current, list: answer }));
      onReadFailure(escalatedFailure([answer]));
    } else {
      setReadFailures((current) => {
        if (current.list === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.list;
        return next;
      });
      setPage(answer);
      onReadFailure(null);
    }
    setLoading(false);
    return !isFailure(answer);
  }, [current, size, name, onReadFailure]);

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
  }, [refresh, current, size, name]);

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
      setReadFailures((current) => {
        if (current.template === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.template;
        return next;
      });
      onReadFailure(null);
      if (row.shared) setPortable(answer as PipelineTemplatePortableView);
      else setEditor(answer as PipelineTemplateView);
    },
    [onReadFailure],
  );

  const openInstantiate = useCallback(
    async (row: PipelineTemplateSummaryView) => {
      setInstantiating(row);
      setInstanceName(`${row.name}-instance`);
      setBindingValues({});
      setParameterJson('{}');
      setFormError(null);
      setInstantiatingPortable(null);
      if (!row.shared) return;
      setBusy(row.id);
      const answer = await getPipelineTemplate(row.id);
      setBusy(null);
      if (isFailure(answer)) {
        setInstantiating(null);
        retryOpenRef.current = () => void openInstantiate(row);
        setReadFailures((current) => ({ ...current, template: answer }));
        onReadFailure(escalatedFailure([answer]));
        return;
      }
      setReadFailures((current) => {
        if (current.template === undefined) {
          return current;
        }
        const next = { ...current };
        delete next.template;
        return next;
      });
      onReadFailure(null);
      setInstantiatingPortable(answer as PipelineTemplatePortableView);
    },
    [onReadFailure],
  );

  const instantiate = async () => {
    if (!instantiating) return;
    const slots = bindingSlots(instantiatingPortable);
    const missing = slots.filter((slot) => !bindingValues[slot.placeholder]?.trim());
    if (missing.length > 0) {
      setFormError(t('pipelines.templates.bindingRequired'));
      return;
    }
    let parameterValues: Record<string, unknown>;
    try {
      const parsed: unknown = JSON.parse(parameterJson);
      if (parsed == null || Array.isArray(parsed) || typeof parsed !== 'object') {
        throw new Error('parameters must be an object');
      }
      parameterValues = parsed as Record<string, unknown>;
    } catch {
      setFormError(t('pipelines.templates.parametersInvalid'));
      return;
    }
    const resourceBindings: PipelineTemplateResourceBinding[] = slots.map((slot) => ({
      ...slot,
      resourceId: (bindingValues[slot.placeholder] ?? '').trim(),
    }));
    setBusy(instantiating.id);
    const answer = await instantiatePipelineTemplate(
      instantiating.id,
      instanceName,
      true,
      resourceBindings,
      parameterValues,
    );
    setBusy(null);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setInstantiating(null);
    setInstantiatingPortable(null);
    onOpenDefinition(answer.id);
  };

  const retryAll = () => {
    retryOpenRef.current?.();
    void refresh();
  };

  const closeInstantiate = () => {
    setInstantiating(null);
    setInstantiatingPortable(null);
  };

  return {
    readFailures,
    page,
    current,
    size,
    name,
    loading,
    editor,
    setEditor,
    portable,
    setPortable,
    instantiating,
    closeInstantiate,
    instantiatingPortable,
    sharing,
    setSharing,
    instanceName,
    setInstanceName,
    bindingValues,
    setBindingValues,
    bindingCatalog,
    parameterJson,
    setParameterJson,
    formError,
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
