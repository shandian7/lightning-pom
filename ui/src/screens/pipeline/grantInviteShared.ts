// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { isFailure, listPipelines } from '../../api/api';
import type { CrossTenantOfferedSide } from '../../api/crossTenantInvites';
import type { EntityFetcher } from '../../components/selectors/EntitySelect';
import type { MessageKey } from '../../i18n/i18n';

export const OFFERED_SIDES: CrossTenantOfferedSide[] = ['UPSTREAM', 'DOWNSTREAM'];

/** This tenant's own pipeline catalogue, searched by name: the issuer picks one side, never types an id. */
export const definitionFetcher: EntityFetcher = async (query, current, size) => {
  const answer = await listPipelines(current, size, query.trim() === '' ? undefined : query.trim());
  if (isFailure(answer)) return answer;
  return {
    ...answer,
    records: answer.records.map((pipeline) => ({
      value: pipeline.id,
      label: `${pipeline.name} · v${pipeline.definitionVersion}`,
    })),
  };
};

export function offeredSideKey(side: CrossTenantOfferedSide): MessageKey {
  return side === 'UPSTREAM'
    ? 'pipelines.grants.invite.side.UPSTREAM'
    : 'pipelines.grants.invite.side.DOWNSTREAM';
}
