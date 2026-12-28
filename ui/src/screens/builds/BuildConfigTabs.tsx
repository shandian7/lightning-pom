// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Tabs } from 'antd';
import type { BuildConfigView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { buildConfigSectionOf, type BuildConfigSection } from './buildConfigSections';
import { HookPanel } from './HookPanel';
import { ReleasePanel } from './ReleasePanel';
import { RunsPanel } from './RunsPanel';

/** Runs, hook and release tabs of one build configuration. */
export function BuildConfigTabs(props: {
  config: BuildConfigView;
  section: BuildConfigSection;
  autoOpenRunId: string | null;
  autoOpenReleaseId?: string | null | undefined;
  onSection: (next: BuildConfigSection) => void;
}) {
  const { config } = props;
  const openRunId = props.autoOpenRunId;
  return (
    <Tabs
      className="lp-page-tabs"
      activeKey={props.section}
      onChange={(key) => props.onSection(buildConfigSectionOf(key))}
      destroyOnHidden
      items={[
        {
          key: 'runs',
          label: t('builds.section.runs'),
          children: <RunsPanel config={config} autoOpenRunId={openRunId} />,
        },
        {
          key: 'hook',
          label: t('builds.hook.button'),
          children: <HookPanel config={config} />,
        },
        {
          key: 'release',
          label: t('builds.section.release'),
          children: <ReleasePanel config={config} autoOpenBatchId={props.autoOpenReleaseId} />,
        },
      ]}
    />
  );
}
