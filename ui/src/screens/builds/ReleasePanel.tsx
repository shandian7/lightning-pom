// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { BuildConfigView } from '../../api/api';
import { ReleaseBatchesTable } from './ReleaseBatchesTable';
import { ReleaseDialogs } from './ReleaseDialogs';
import { useReleasePanel } from './useReleasePanel';

/**
 * One configuration's release batches, as the config page's 发布 tab.
 *
 * <p>The batch and its targets, "copy this release" (a prefilled form), "release again" (the same request,
 * confirmed), "retry the failed machines only" (a new batch over the failed subset) and "roll back to the
 * previous successful release" (a normal release of an older succeeded run, prefilled from the configuration
 * history). Rollback is deliberately not a file-level restore: the earlier run's artifacts are shipped again.
 *
 * <p>A new release starts from a run picker rather than a row: the artifacts belong to a succeeded run, so
 * the tab asks which one before it opens the form.
 */
export function ReleasePanel(props: {
  config: BuildConfigView;
  autoOpenBatchId?: string | null | undefined;
}) {
  const panel = useReleasePanel(props.config.id, props.autoOpenBatchId);
  return (
    <>
      <ReleaseBatchesTable panel={panel} />
      <ReleaseDialogs config={props.config} panel={panel} />
    </>
  );
}
