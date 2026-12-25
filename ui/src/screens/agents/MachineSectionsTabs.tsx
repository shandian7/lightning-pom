// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Flex, Tabs } from 'antd';
import type { Agent } from '../../api/api';
import { t } from '../../i18n/i18n';
import { DockerCard } from './docker/DockerCard';
import { FileBrowserCard } from './FileBrowserCard';
import { MachineCommands } from './MachineCommands';
import { MachineOverview } from './MachineOverview';
import { machineSectionOf, type MachineSection } from './machineSections';
import { MetricHistoryCard } from './MetricHistoryCard';
import { ServiceCard } from './ServiceCard';
import { TransfersPanel } from '../transfers/TransfersPanel';

/** The per-machine section tabs; each tab owns its own reads once mounted. */
export function MachineSectionsTabs(props: {
  agent: Agent;
  section: MachineSection;
  onSection: (next: MachineSection) => void;
}) {
  return (
    <Tabs
      className="lp-page-tabs"
      activeKey={props.section}
      onChange={(key) => props.onSection(machineSectionOf(key))}
      destroyOnHidden
      items={[
        {
          key: 'overview',
          label: t('agents.section.overview'),
          children: <MachineOverview agent={props.agent} />,
        },
        {
          key: 'commands',
          label: t('agents.section.commands'),
          children: <MachineCommands agent={props.agent} />,
        },
        {
          key: 'services',
          label: t('agents.section.services'),
          children: <ServiceCard agent={props.agent} />,
        },
        {
          key: 'docker',
          label: t('agents.section.docker'),
          children: <DockerCard agent={props.agent} />,
        },
        {
          key: 'files',
          label: t('agents.section.files'),
          children: <FileBrowserCard agent={props.agent} />,
        },
        {
          key: 'transfers',
          label: t('agents.section.transfers'),
          children: <TransfersPanel agentId={props.agent.id} />,
        },
        {
          key: 'metrics',
          label: t('agents.section.metrics'),
          children: (
            <Flex vertical gap={16}>
              <MetricHistoryCard agent={props.agent} />
            </Flex>
          ),
        },
      ]}
    />
  );
}
