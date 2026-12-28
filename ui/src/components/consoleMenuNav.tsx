// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import {
  ApiOutlined,
  AuditOutlined,
  BellOutlined,
  BookOutlined,
  BranchesOutlined,
  BuildOutlined,
  CloudUploadOutlined,
  CodeOutlined,
  ContainerOutlined,
  HddOutlined,
  HomeOutlined,
  KeyOutlined,
  MessageOutlined,
  SettingOutlined,
  TeamOutlined,
} from '@ant-design/icons';
import { Badge } from 'antd';
import type { ReactNode } from 'react';
import type { RailStatus } from '../hooks/useRailStatus';
import { t } from '../i18n/i18n';
import type { Tab } from '../tabs';

export type NavLeaf = { key: Tab; label: ReactNode; icon: ReactNode; title?: string };
export type NavEntry =
  NavLeaf | { type: 'group'; groupKey: string; label: ReactNode; children: NavLeaf[] };

/**
 * The screens cluster by the job they serve: what has to be watched, what gets built and shipped, and what
 * runs the platform itself. Home stands alone above the three - it is the landing screen, not a peer of any
 * group - and every screen including upgrades is reachable here, so no feature lives only in the header.
 */
export function buildConsoleNav(
  status: RailStatus | undefined,
  groupLabel: (groupKey: string, text: string) => ReactNode,
): NavEntry[] {
  return [
    { key: 'home', label: t('nav.home'), icon: <HomeOutlined /> },
    {
      type: 'group',
      groupKey: 'ops',
      label: groupLabel('ops', t('nav.group.ops')),
      children: [
        { key: 'agents', label: t('nav.agents'), icon: <HddOutlined /> },
        { key: 'assets', label: t('nav.assets'), icon: <KeyOutlined /> },
        {
          key: 'alerts',
          // A firing alert shows a dot here and nowhere else in the rail; the count arrives with the
          // backend's activeFiring field later. The plain-string title is what the collapsed rail's
          // hover tooltip reads - the label itself is JSX (the Badge), and an explicit title keeps
          // the tooltip to one clean line of text.
          title: t('nav.alerts'),
          label: (
            <Badge
              {...(status?.alertActive === undefined ? {} : { dot: status.alertActive })}
              title={t('nav.alerts')}
            >
              <span>{t('nav.alerts')}</span>
            </Badge>
          ),
          icon: <BellOutlined />,
        },
      ],
    },
    {
      type: 'group',
      groupKey: 'delivery',
      label: groupLabel('delivery', t('nav.group.delivery')),
      children: [
        { key: 'scripts', label: t('nav.scripts'), icon: <CodeOutlined /> },
        { key: 'builds', label: t('nav.builds'), icon: <BuildOutlined /> },
        { key: 'pipelines', label: t('nav.pipelines'), icon: <BranchesOutlined /> },
        { key: 'registries', label: t('nav.registries'), icon: <ContainerOutlined /> },
      ],
    },
    {
      type: 'group',
      groupKey: 'ai',
      label: groupLabel('ai', t('nav.group.ai')),
      children: [
        { key: 'ai', label: t('nav.ai'), icon: <MessageOutlined /> },
        { key: 'mcp', label: t('nav.mcp'), icon: <ApiOutlined /> },
        { key: 'kb', label: t('nav.kb'), icon: <BookOutlined /> },
      ],
    },
    {
      type: 'group',
      groupKey: 'platform',
      label: groupLabel('platform', t('nav.group.platform')),
      children: [
        { key: 'audit', label: t('nav.audit'), icon: <AuditOutlined /> },
        { key: 'org', label: t('nav.org'), icon: <TeamOutlined /> },
        { key: 'system', label: t('nav.system'), icon: <SettingOutlined /> },
        {
          key: 'upgrades',
          title: t('nav.upgrades'),
          label: (
            <Badge
              {...(status?.upgradeAvailable === undefined ? {} : { dot: status.upgradeAvailable })}
              title={t('nav.upgrades')}
            >
              <span>{t('nav.upgrades')}</span>
            </Badge>
          ),
          icon: <CloudUploadOutlined />,
        },
      ],
    },
  ];
}
