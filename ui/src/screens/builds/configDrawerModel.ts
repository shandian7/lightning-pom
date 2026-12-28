// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { BuildConfigView, BuildRepositoryView, BuildType } from '../../api/api';

export type ConfigForm = {
  name: string;
  repositoryId: string;
  branch: string;
  type: BuildType;
  buildCommand?: string | undefined;
  dockerfile?: string | undefined;
  imageTag?: string | undefined;
  artifactPaths: string;
  retentionDays: number;
  scheduleCron?: string | undefined;
  newCommitOnly?: boolean | undefined;
};

/** Normalize absent optional fields: an untouched `undefined` and `null` from the row are the same draft. */
export function snapshot(values: Partial<ConfigForm> | undefined): string {
  return JSON.stringify({
    name: values?.name ?? '',
    repositoryId: values?.repositoryId ?? '',
    branch: values?.branch ?? '',
    type: values?.type ?? 'SHELL',
    buildCommand: values?.buildCommand ?? '',
    dockerfile: values?.dockerfile ?? '',
    imageTag: values?.imageTag ?? '',
    artifactPaths: values?.artifactPaths ?? '',
    retentionDays: values?.retentionDays ?? 14,
    scheduleCron: values?.scheduleCron ?? '',
    newCommitOnly: values?.newCommitOnly === true,
  });
}

export function initialFor(
  config: BuildConfigView | 'new',
  repositories: BuildRepositoryView[],
): ConfigForm {
  if (config === 'new') {
    return {
      name: '',
      repositoryId: repositories[0]?.id ?? '',
      branch: repositories[0]?.kind === 'SVN' ? 'HEAD' : 'main',
      type: 'SHELL',
      artifactPaths: '',
      retentionDays: 14,
    };
  }
  return {
    name: config.name,
    repositoryId: config.repositoryId,
    branch: config.branch,
    type: config.type,
    buildCommand: config.buildCommand ?? undefined,
    dockerfile: config.dockerfile ?? undefined,
    imageTag: config.imageTag ?? undefined,
    artifactPaths: config.artifactPaths.join('\n'),
    retentionDays: config.retentionDays,
    scheduleCron: config.scheduleCron ?? undefined,
    newCommitOnly: config.newCommitOnly,
  };
}
