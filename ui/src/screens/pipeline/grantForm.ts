// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useState } from 'react';
import {
  createPipelineGrant,
  isFailure,
  type PipelineGrantDirection,
  type PipelineGrantScope,
  type PipelineGrantWrite,
} from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { useLocalWriteFailure } from '../../components/LocalWriteFailure';

/** State of the direct-grant creation form, extracted so the screen keeps only list state. */
export function useGrantCreateForm(options: {
  direction: PipelineGrantDirection;
  onCreated: () => Promise<boolean>;
}) {
  const { direction, onCreated } = options;
  const [creating, setCreating] = useState(false);
  const [busy, setBusy] = useState(false);
  const [formDirection, setFormDirection] = useState<PipelineGrantDirection>('INBOUND');
  const [counterpartyTenantId, setCounterpartyTenantId] = useState('');
  const [upstreamDefinitionId, setUpstreamDefinitionId] = useState('');
  const [downstreamDefinitionId, setDownstreamDefinitionId] = useState('');
  const [scopes, setScopes] = useState<PipelineGrantScope[]>(['TRIGGER']);
  const [expiresInHours, setExpiresInHours] = useState<number | null>(null);
  const [enabled, setEnabled] = useState(true);
  const createWrite = useLocalWriteFailure(useReporter(), 'pipeline-grants-create');
  const createDirty =
    creating &&
    (counterpartyTenantId.trim().length > 0 ||
      upstreamDefinitionId.trim().length > 0 ||
      downstreamDefinitionId.trim().length > 0 ||
      expiresInHours !== null ||
      formDirection !== direction ||
      !enabled ||
      scopes.length !== 1 ||
      scopes[0] !== 'TRIGGER');
  const closeCreate = useCallback(() => {
    createWrite.clear();
    setCreating(false);
  }, [createWrite.clear]);
  const requestCloseCreate = useDirtyClose(createDirty, closeCreate);

  const open = () => {
    createWrite.clear();
    setFormDirection(direction);
    setCounterpartyTenantId('');
    setUpstreamDefinitionId('');
    setDownstreamDefinitionId('');
    setScopes(['TRIGGER']);
    setExpiresInHours(null);
    setEnabled(true);
    setCreating(true);
  };

  const canSubmit =
    counterpartyTenantId.trim().length > 0 &&
    upstreamDefinitionId.trim().length > 0 &&
    downstreamDefinitionId.trim().length > 0 &&
    scopes.length > 0;

  const submit = async () => {
    if (!canSubmit) return;
    const body: PipelineGrantWrite = {
      direction: formDirection,
      counterpartyTenantId: counterpartyTenantId.trim(),
      upstreamDefinitionId: upstreamDefinitionId.trim(),
      downstreamDefinitionId: downstreamDefinitionId.trim(),
      scopes,
      enabled,
      expiresAtEpochMillis:
        expiresInHours == null ? null : Date.now() + expiresInHours * 60 * 60 * 1000,
    };
    setBusy(true);
    const answer = await createPipelineGrant(body);
    setBusy(false);
    if (isFailure(answer)) {
      createWrite.note(answer);
      return;
    }
    createWrite.note(null);
    setCreating(false);
    await onCreated();
  };

  return {
    creating,
    busy,
    formDirection,
    setFormDirection,
    counterpartyTenantId,
    setCounterpartyTenantId,
    upstreamDefinitionId,
    setUpstreamDefinitionId,
    downstreamDefinitionId,
    setDownstreamDefinitionId,
    scopes,
    setScopes,
    expiresInHours,
    setExpiresInHours,
    enabled,
    setEnabled,
    createWrite,
    requestCloseCreate,
    open,
    canSubmit,
    submit,
  };
}
