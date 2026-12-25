// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  createPipelineChain,
  deletePipelineChain,
  isFailure,
  listPipelines,
  listPipelineChains,
  listPipelineGrants,
  updatePipelineChain,
  type Failure,
  type Page,
  type PipelineChainOnBusy,
  type PipelineChainOnStatus,
  type PipelineChainView,
  type PipelineChainWrite,
  type PipelineDefinitionSummaryView,
  type PipelineGrantView,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';

export const CHAIN_STATUSES: PipelineChainOnStatus[] = [
  'SUCCEEDED',
  'FAILED',
  'PARTIAL',
  'ABNORMAL',
  'CANCELLED',
  'ANY',
];

/** The chain list's reads, editor form state and writes; the card renders the table and editor modal over it. */
export function usePipelineChains(definitionId: string) {
  const permissions = usePermissions();
  const onReadFailure = useReport('pipeline-chains-read');
  const onWriteFailure = useReport('pipeline-chains-write');
  const onReadFailureRef = useRef(onReadFailure);
  onReadFailureRef.current = onReadFailure;
  const [readFailures, setReadFailures] = useState<{
    chains?: Failure;
    definitions?: Failure;
    grants?: Failure;
  }>({});
  const [page, setPage] = useState<Page<PipelineChainView> | null>(null);
  const [definitions, setDefinitions] = useState<PipelineDefinitionSummaryView[]>([]);
  const [grants, setGrants] = useState<PipelineGrantView[]>([]);
  const [grantId, setGrantId] = useState<string | null>(null);
  const [current, setCurrent] = useState(1);
  const [size, setSize] = useState(10);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<PipelineChainView | 'new' | null>(null);
  const [downstreamDefinitionId, setDownstreamDefinitionId] = useState<string | undefined>();
  const [onStatus, setOnStatus] = useState<PipelineChainOnStatus>('SUCCEEDED');
  const [whenExpression, setWhenExpression] = useState('');
  const [onBusy, setOnBusy] = useState<PipelineChainOnBusy>('SKIP');
  const [queueTtlSeconds, setQueueTtlSeconds] = useState(3600);
  const [enabled, setEnabled] = useState(true);
  const [parameterMapping, setParameterMapping] = useState('{}');

  const mayReadGrants = permissions.can('MANAGE_PIPELINE_GRANTS');

  const reload = useCallback(async () => {
    setLoading(true);
    const [chainAnswer, definitionAnswer, grantAnswer] = await Promise.all([
      listPipelineChains(definitionId, current, size),
      listPipelines(1, 200),
      mayReadGrants ? listPipelineGrants('OUTBOUND', 1, 200) : Promise.resolve(null),
    ]);
    const failures: { chains?: Failure; definitions?: Failure; grants?: Failure } = {};
    if (isFailure(chainAnswer)) {
      failures.chains = chainAnswer;
    } else {
      setPage(chainAnswer);
    }
    if (isFailure(definitionAnswer)) {
      failures.definitions = definitionAnswer;
    } else {
      setDefinitions(definitionAnswer.records);
    }
    if (grantAnswer !== null) {
      if (isFailure(grantAnswer)) {
        failures.grants = grantAnswer;
      } else if (Array.isArray(grantAnswer.records)) {
        setGrants(
          grantAnswer.records.filter((grant) => grant.upstreamDefinitionId === definitionId),
        );
      }
    }
    setReadFailures(failures);
    onReadFailureRef.current(escalatedFailure(Object.values(failures)));
    setLoading(false);
  }, [definitionId, current, size, mayReadGrants]);

  useEffect(() => {
    void reload();
  }, [reload]);

  // The editor opener only drives setState, so it stays stable across renders.
  const open = useCallback((chain: PipelineChainView | 'new') => {
    setEditing(chain);
    setGrantId(chain === 'new' ? null : chain.grantId);
    setDownstreamDefinitionId(chain === 'new' ? undefined : chain.downstreamDefinitionId);
    setOnStatus(chain === 'new' ? 'SUCCEEDED' : chain.onStatus);
    setWhenExpression(chain === 'new' ? '' : (chain.whenExpression ?? ''));
    setOnBusy(chain === 'new' ? 'SKIP' : chain.onBusy);
    setQueueTtlSeconds(chain === 'new' ? 3600 : chain.queueTtlSeconds);
    setEnabled(chain === 'new' ? true : chain.enabled);
    setParameterMapping(chain === 'new' ? '{}' : JSON.stringify(chain.parameterMapping, null, 2));
  }, []);

  const save = async () => {
    if (!editing || !downstreamDefinitionId) return;
    let mapping: Record<string, string>;
    try {
      const parsed: unknown = JSON.parse(parameterMapping);
      if (
        typeof parsed !== 'object' ||
        parsed === null ||
        Array.isArray(parsed) ||
        Object.values(parsed).some((value) => typeof value !== 'string')
      ) {
        throw new Error('mapping');
      }
      mapping = parsed as Record<string, string>;
    } catch {
      onWriteFailure({
        kind: 'unknown',
        code: 'PIPELINE_CHAIN_INVALID',
        message: { text: t('pipelines.chains.mappingInvalid') },
      });
      return;
    }
    const body: PipelineChainWrite = {
      downstreamDefinitionId,
      downstreamDefinitionVersion: editing === 'new' ? null : editing.downstreamDefinitionVersion,
      parameterMapping: mapping,
      onStatus,
      whenExpression: whenExpression.trim(),
      onBusy,
      queueTtlSeconds,
      grantId,
      enabled,
    };
    setBusy(true);
    const answer =
      editing === 'new'
        ? await createPipelineChain(definitionId, body)
        : await updatePipelineChain(editing.id, body);
    setBusy(false);
    if (isFailure(answer)) return onWriteFailure(answer);
    onWriteFailure(null);
    setEditing(null);
    await reload();
  };

  const remove = useCallback(
    async (chain: PipelineChainView) => {
      setBusy(true);
      const answer = await deletePipelineChain(chain.id);
      setBusy(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      await reload();
    },
    [onWriteFailure, reload],
  );

  const toggle = useCallback(
    async (chain: PipelineChainView) => {
      setBusy(true);
      const answer = await updatePipelineChain(chain.id, { enabled: !chain.enabled });
      setBusy(false);
      if (isFailure(answer)) return onWriteFailure(answer);
      onWriteFailure(null);
      await reload();
    },
    [onWriteFailure, reload],
  );

  // Both names are resolved per rendered cell; scanning the definition and grant lists there made the
  // table's cost grow with the tenant's catalogue. One Map per read keeps the cell lookups O(1).
  const definitionNames = useMemo(
    () => new Map(definitions.map((definition) => [definition.id, definition.name])),
    [definitions],
  );
  const grantsById = useMemo(() => new Map(grants.map((grant) => [grant.id, grant])), [grants]);

  const definitionName = useCallback(
    (id: string) => definitionNames.get(id) ?? id,
    [definitionNames],
  );

  const now = Date.now();
  const selectableGrants = grants.filter(
    (grant) =>
      grant.approved &&
      grant.enabled &&
      grant.scopes.includes('TRIGGER') &&
      (grant.expiresAtEpochMillis == null || grant.expiresAtEpochMillis > now),
  );

  const grantFor = useCallback(
    (chain: PipelineChainView) => (chain.grantId ? (grantsById.get(chain.grantId) ?? null) : null),
    [grantsById],
  );

  // The colour is derived from the same condition as the sentence, never from comparing the rendered
  // string - a translation change (or a new locale) must not silently recolour the state.
  const grantState = useCallback(
    (grant: PipelineGrantView): { color: string; label: string } => {
      if (!grant.enabled) return { color: 'red', label: t('pipelines.grants.revoked') };
      if (grant.expiresAtEpochMillis != null && grant.expiresAtEpochMillis <= Date.now()) {
        return { color: 'red', label: t('pipelines.grants.expired') };
      }
      return grant.approved
        ? { color: 'green', label: t('pipelines.grants.approved') }
        : { color: 'orange', label: t('pipelines.grants.pending') };
    },
    [t],
  );

  return {
    definitionId,
    readFailures,
    page,
    definitions,
    grants,
    grantId,
    setGrantId,
    current,
    setCurrent,
    size,
    setSize,
    loading,
    busy,
    editing,
    setEditing,
    downstreamDefinitionId,
    setDownstreamDefinitionId,
    onStatus,
    setOnStatus,
    whenExpression,
    setWhenExpression,
    onBusy,
    setOnBusy,
    queueTtlSeconds,
    setQueueTtlSeconds,
    enabled,
    setEnabled,
    parameterMapping,
    setParameterMapping,
    reload,
    open,
    save,
    remove,
    toggle,
    definitionName,
    grantFor,
    grantState,
    selectableGrants,
  };
}

export type PipelineChainsModel = ReturnType<typeof usePipelineChains>;
