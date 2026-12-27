// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, type CSSProperties, type ReactNode } from 'react';
import {
  isFailure,
  listAgentFileRoots,
  listAssets,
  listContainers,
  listMembers,
  listScripts,
  type Page,
} from '../../api/api';
import { EntitySelect, type EntityFetcher, type EntityOption } from './EntitySelect';

export interface DomainSelectProps {
  value?: string | string[] | undefined;
  onChange?: ((value: string | string[]) => void) | undefined;
  mode?: 'multiple' | undefined;
  placeholder: string;
  ariaLabel: string;
  allowClear?: boolean | undefined;
  disabled?: boolean | undefined;
  initialOptions?: EntityOption[] | undefined;
  style?: CSSProperties | undefined;
  className?: string | undefined;
}

function filterOptions(records: EntityOption[], query: string): EntityOption[] {
  const needle = query.trim().toLowerCase();
  if (needle === '') {
    return records;
  }
  return records.filter(
    (entry) =>
      entry.label.toLowerCase().includes(needle) ||
      (entry.secondary?.toLowerCase().includes(needle) ?? false),
  );
}

function singlePage(records: EntityOption[]): Page<EntityOption> {
  return {
    records,
    total: records.length,
    size: records.length || 20,
    current: 1,
    pages: 1,
  };
}

export function MemberSelect(props: DomainSelectProps): ReactNode {
  const fetchMembers: EntityFetcher = useCallback(async (query, current, size) => {
    const answer = await listMembers(current, size);
    if (isFailure(answer)) {
      return answer;
    }
    const mapped = answer.records.map((member) => ({
      value: member.id,
      label: member.displayName?.trim() || member.loginName,
      secondary: member.loginName,
    }));
    const records = filterOptions(mapped, query);
    return {
      ...answer,
      records,
      total: query.trim() === '' ? answer.total : records.length,
    };
  }, []);

  return <EntitySelect {...props} fetch={fetchMembers} />;
}

export function ScriptSelect(props: DomainSelectProps): ReactNode {
  const fetchScripts: EntityFetcher = useCallback(async (query, current, size) => {
    const answer = await listScripts(current, size, query);
    if (isFailure(answer)) {
      return answer;
    }
    const mapped = answer.records.map((script) => ({
      value: script.id,
      label: script.name,
      secondary: script.description ?? undefined,
    }));
    const records = filterOptions(mapped, query);
    return {
      ...answer,
      records,
      total: query.trim() === '' ? answer.total : records.length,
    };
  }, []);

  return <EntitySelect {...props} fetch={fetchScripts} />;
}

export function AssetSelect(props: DomainSelectProps): ReactNode {
  const fetchAssets: EntityFetcher = useCallback(async (query, current, size) => {
    const answer = await listAssets(current, size, query);
    if (isFailure(answer)) {
      return answer;
    }
    const mapped = answer.records.map((asset) => ({
      value: asset.id,
      label: asset.name,
      secondary: asset.host,
    }));
    const records = filterOptions(mapped, query);
    return {
      ...answer,
      records,
      total: query.trim() === '' ? answer.total : records.length,
    };
  }, []);

  return <EntitySelect {...props} fetch={fetchAssets} />;
}

export function FileRootSelect(props: DomainSelectProps & { agentId: string }): ReactNode {
  const { agentId, ...rest } = props;
  const fetchRoots: EntityFetcher = useCallback(
    async (query) => {
      if (agentId === '') {
        return singlePage([]);
      }
      const answer = await listAgentFileRoots(agentId);
      if (isFailure(answer)) {
        return answer;
      }
      const mapped = answer.map((entry) => ({
        value: entry.name,
        label: entry.name,
        secondary: entry.path || undefined,
      }));
      return singlePage(filterOptions(mapped, query));
    },
    [agentId],
  );

  return (
    <EntitySelect
      key={agentId}
      {...rest}
      disabled={props.disabled || agentId === ''}
      fetch={fetchRoots}
    />
  );
}

export function ContainerSelect(props: DomainSelectProps & { agentId: string }): ReactNode {
  const { agentId, ...rest } = props;
  const fetchContainers: EntityFetcher = useCallback(
    async (query) => {
      const answer = await listContainers(agentId);
      if (isFailure(answer)) {
        return answer;
      }
      const mapped = answer.rows.map((container) => ({
        value: container.id,
        label: container.name || container.id.slice(0, 12),
        secondary: container.image,
      }));
      return singlePage(filterOptions(mapped, query));
    },
    [agentId],
  );

  return <EntitySelect key={agentId} {...rest} fetch={fetchContainers} />;
}
