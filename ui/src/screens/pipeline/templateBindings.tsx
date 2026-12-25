// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useMemo, type ReactNode } from 'react';
import {
  isFailure,
  listAgents,
  listAlertChannels,
  listAssets,
  listBuildConfigs,
  listScripts,
  type Agent,
  type AlertChannelView,
  type AssetView,
  type BuildConfigView,
  type Failure,
  type Member,
  type Page,
  type PipelineDefinitionSummaryView,
  type PipelineTemplatePortableView,
  type PipelineTemplateResourceType,
  type ScriptView,
} from '../../api/api';
import {
  EntitySelect,
  type EntityFetcher,
  type EntityOption,
} from '../../components/selectors/EntitySelect';
import { shortId } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { bindingPickKey } from './i18n/labels';

export type BindingSlot = { placeholder: string; resourceType: PipelineTemplateResourceType };

/** The tenant's own catalogues behind the binding slots. Every slot that names one of these types offers a
 *  picker; only a slot with no readable catalogue (a secret outside this deployment's model) degrades to an
 *  id input. */
export type BindingCatalog = {
  builds: BuildConfigView[];
  scripts: ScriptView[];
  agents: Agent[];
  channels: AlertChannelView[];
  assets: AssetView[];
  // The stage editor's pickers ride along with the binding catalogues: both read the same tenant
  // resources, and one mount-time pass keeps the two from drifting.
  members: Member[];
  membersFailed: boolean;
  pipelines: PipelineDefinitionSummaryView[];
};

export const EMPTY_CATALOG: BindingCatalog = {
  builds: [],
  scripts: [],
  agents: [],
  channels: [],
  assets: [],
  members: [],
  membersFailed: false,
  pipelines: [],
};

/** The readable line for one catalogue row; an asset names its host because two hosts can share a name. */
function optionLabel(
  resourceType: PipelineTemplateResourceType,
  record: { id: string; name: string; host?: string },
): string {
  if (resourceType === 'SECRET') {
    return `${record.name}${record.host ? ` (${record.host})` : ''}`;
  }
  return record.name;
}

/**
 * One slot's page of options, read from the same endpoint the picker searches. A catalogue longer than one
 * page used to lose its tail silently - the picker showed what fit and never said so - so the options come
 * from the tenant's own list route with the query pushed down rather than from a fixed first page.
 */
async function fetchBindingPage(
  resourceType: PipelineTemplateResourceType,
  query: string,
  current: number,
  size: number,
): Promise<Page<EntityOption> | Failure> {
  switch (resourceType) {
    case 'BUILD_CONFIG': {
      const answer = await listBuildConfigs(current, size, query);
      return isFailure(answer)
        ? answer
        : { ...answer, records: answer.records.map((row) => ({ value: row.id, label: row.name })) };
    }
    case 'SCRIPT': {
      const answer = await listScripts(current, size, query);
      return isFailure(answer)
        ? answer
        : { ...answer, records: answer.records.map((row) => ({ value: row.id, label: row.name })) };
    }
    case 'AGENT': {
      const answer = await listAgents(current, size, query);
      return isFailure(answer)
        ? answer
        : { ...answer, records: answer.records.map((row) => ({ value: row.id, label: row.name })) };
    }
    case 'CHANNEL': {
      const answer = await listAlertChannels(current, size, query);
      return isFailure(answer)
        ? answer
        : {
            ...answer,
            records: answer.records.map((row) => ({
              value: row.id,
              label: row.name,
              secondary: row.kind,
            })),
          };
    }
    default: {
      const answer = await listAssets(current, size, query);
      return isFailure(answer)
        ? answer
        : {
            ...answer,
            records: answer.records.map((row) => ({
              value: row.id,
              label: optionLabel(resourceType, row),
            })),
          };
    }
  }
}

/** The row already bound in an edit, so the picker can name it before the catalogue page arrives. */
function boundOption(catalog: BindingCatalog, slot: BindingSlot, value: string): EntityOption {
  const rows: Array<{ id: string; name: string; host?: string }> =
    slot.resourceType === 'BUILD_CONFIG'
      ? catalog.builds
      : slot.resourceType === 'SCRIPT'
        ? catalog.scripts
        : slot.resourceType === 'AGENT'
          ? catalog.agents
          : slot.resourceType === 'CHANNEL'
            ? catalog.channels
            : catalog.assets;
  const found = rows.find((row) => row.id === value);
  return {
    value,
    label: found === undefined ? shortId(value) : optionLabel(slot.resourceType, found),
  };
}

export function BindingSlotSelect(props: {
  slot: BindingSlot;
  catalog: BindingCatalog;
  value?: string;
  onChange: (value: string) => void;
}): ReactNode {
  const resourceType = props.slot.resourceType;
  const fetch: EntityFetcher = useCallback(
    (query, current, size) => fetchBindingPage(resourceType, query, current, size),
    [resourceType],
  );
  const initialOptions = useMemo(
    () => (props.value ? [boundOption(props.catalog, props.slot, props.value)] : []),
    [props.catalog, props.slot, props.value],
  );

  return (
    <EntitySelect
      value={props.value}
      onChange={(next) => props.onChange(next as string)}
      fetch={fetch}
      initialOptions={initialOptions}
      placeholder={t(bindingPickKey(resourceType))}
      ariaLabel={props.slot.placeholder}
      allowClear
      style={{ width: '100%' }}
    />
  );
}

function resourceTypeOf(placeholder: string): PipelineTemplateResourceType {
  if (placeholder.startsWith('{{secret:')) return 'SECRET';
  if (placeholder.includes('.buildConfigId')) return 'BUILD_CONFIG';
  if (
    placeholder.includes('.scriptId') ||
    placeholder.includes('.preScriptId') ||
    placeholder.includes('.postScriptId')
  ) {
    return 'SCRIPT';
  }
  if (
    placeholder.includes('.agentId') ||
    placeholder.includes('.agentIds.') ||
    placeholder.includes('.targets.')
  ) {
    return 'AGENT';
  }
  return 'CHANNEL';
}

export function bindingSlots(view: PipelineTemplatePortableView | null): BindingSlot[] {
  if (!view) return [];
  const placeholders = new Set<string>();
  for (const stage of view.stages) {
    const config = stage.config;
    for (const value of [
      config.buildConfigId,
      config.scriptId,
      config.agentId,
      config.preScriptId,
      config.postScriptId,
      config.channelId,
      ...(config.agentIds ?? []),
      ...(config.targets ?? []).map((target) => target.agentId),
      ...Object.values(config.secretRefs ?? {}),
    ]) {
      if (value) placeholders.add(value);
    }
  }
  return [...placeholders].map((placeholder) => ({
    placeholder,
    resourceType: resourceTypeOf(placeholder),
  }));
}
