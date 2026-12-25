// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Spin, Tabs } from 'antd';
import { lazy, Suspense } from 'react';
import type { AssetView } from '../../api/api';
import { t } from '../../i18n/i18n';
import { AssetFilesScreen } from '../AssetFiles';
import { AssetConnectionCard } from './AssetConnectionCard';
import { assetSectionOf, type AssetSection } from './assetDetailModel';

const TerminalPanel = lazy(() =>
  import('./TerminalPanel').then((module) => ({ default: module.TerminalPanel })),
);

export function AssetDetailTabs(props: {
  asset: AssetView;
  section: AssetSection;
  busy: string | null;
  canTerminal: boolean;
  canFiles: boolean;
  canCreate: boolean;
  onSection: (next: AssetSection) => void;
  onProbe: () => Promise<void>;
  onReset: () => void;
  onEdit: () => void;
  onDelete: () => void;
}) {
  const { asset, section } = props;
  return (
    <Tabs
      className="lp-page-tabs"
      activeKey={section}
      onChange={(key) => props.onSection(assetSectionOf(key))}
      destroyOnHidden
      items={[
        {
          key: 'connection',
          label: t('assets.section.connection'),
          children: (
            <AssetConnectionCard
              asset={asset}
              busy={props.busy}
              onProbe={props.onProbe}
              onReset={props.onReset}
              onEdit={props.onEdit}
              onDelete={props.onDelete}
            />
          ),
        },
        // The two work tabs are gated by their own button codes: a role without READ_FILES has no
        // business seeing a file manager, and one without OPEN_TERMINAL no terminal. Backend still guards.
        ...(props.canTerminal
          ? [
              {
                key: 'terminal',
                label: t('assets.section.terminal'),
                children: (
                  <Suspense fallback={<Spin description={t('app.loadingScreen')} />}>
                    <TerminalPanel
                      asset={asset}
                      canProbe={props.canCreate}
                      onProbe={props.onProbe}
                      onOpenConnection={() => props.onSection('connection')}
                    />
                  </Suspense>
                ),
              },
            ]
          : []),
        ...(props.canFiles
          ? [
              {
                key: 'files',
                label: t('assets.section.files'),
                children: <AssetFilesScreen asset={asset} />,
              },
            ]
          : []),
      ]}
    />
  );
}
