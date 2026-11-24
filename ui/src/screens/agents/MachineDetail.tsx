import { ArrowLeftOutlined } from '@ant-design/icons';
import { Button, Card, Flex, Popconfirm, Space, Spin, Tabs, Tag, Typography } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { isFailure, readAgent, revokeAgent, type Agent } from '../../api/api';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';
import type { Reporter } from '../../components/FailureAlert';
import { Can } from '../../permissions/PermissionProvider';
import { DockerCard } from './docker/DockerCard';
import { FileBrowserCard } from './FileBrowserCard';
import { MachineCommands } from './MachineCommands';
import { MachineOverview } from './MachineOverview';
import { MetricHistoryCard } from './MetricHistoryCard';
import { ServiceCard } from './ServiceCard';
import { TransfersPanel } from '../transfers/TransfersPanel';

export const MACHINE_SECTIONS = [
  'overview',
  'commands',
  'services',
  'docker',
  'files',
  'transfers',
  'metrics',
] as const;
export type MachineSection = (typeof MACHINE_SECTIONS)[number];

export function machineSectionOf(value: string | undefined): MachineSection {
  return (MACHINE_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as MachineSection)
    : 'overview';
}

/**
 * One machine as its own page. The list used to render this whole stack below itself; the tab bar is the
 * split between "what is this machine" and the six things an operator does to it. The section is a hash
 * segment (`#/agents/<id>/docker`), so a hand-over link opens the same tab.
 */
export function MachineDetail(props: {
  agentId: string;
  initialAgent: Agent | null;
  section: MachineSection;
  onSection: (next: MachineSection) => void;
  onBack: () => void;
  report: Reporter;
}) {
  const onRead = props.report('machine-detail');
  const [agent, setAgent] = useState<Agent | null>(() =>
    props.initialAgent !== null && props.initialAgent.id === props.agentId
      ? props.initialAgent
      : null,
  );
  const [loading, setLoading] = useState(agent === null);
  const [revoking, setRevoking] = useState(false);
  const attempted = useRef<string | null>(null);

  // The list already holds the row when the operator clicked it. A direct link has no row, so it walks the
  // roster pages once; either way the refreshed list can hand a newer copy of the same machine.
  useEffect(() => {
    if (props.initialAgent !== null && props.initialAgent.id === props.agentId) {
      setAgent(props.initialAgent);
      setLoading(false);
    }
  }, [props.agentId, props.initialAgent]);

  useEffect(() => {
    if (agent !== null && agent.id === props.agentId) {
      setLoading(false);
      return;
    }
    // One walk per id. A failed read is an answer too; without this guard the null it leaves behind is a
    // dependency change that would ask the same unreadable id again forever.
    if (attempted.current === props.agentId) {
      return;
    }
    attempted.current = props.agentId;
    let live = true;
    setLoading(true);
    void readAgent(props.agentId).then((answer) => {
      if (!live) {
        return;
      }
      setLoading(false);
      if (isFailure(answer)) {
        onRead(answer);
        setAgent(null);
        return;
      }
      onRead(null);
      setAgent(answer);
    });
    return () => {
      live = false;
    };
  }, [agent, onRead, props.agentId]);

  const onRevoke = async () => {
    if (agent === null) {
      return;
    }
    setRevoking(true);
    const answer = await revokeAgent(agent.id);
    setRevoking(false);
    if (isFailure(answer)) {
      onRead(answer);
      return;
    }
    onRead(null);
    setAgent(answer);
  };

  return (
    <>
      <div className="lp-detail-head">
        <Button
          type="text"
          className="lp-detail-back"
          icon={<ArrowLeftOutlined />}
          onClick={props.onBack}
        >
          {t('agents.detail.back')}
        </Button>
        {agent !== null ? (
          <Flex vertical gap={4}>
            <Typography.Title level={2} className="lp-detail-title">
              {agent.name}
            </Typography.Title>
            <Space size={10} wrap className="lp-detail-meta">
              {agent.revokedAtEpochMillis !== null ? (
                <Tag>{t('common.revokedAt', { at: when(agent.revokedAtEpochMillis) })}</Tag>
              ) : (
                <Tag color="green">{t('common.active')}</Tag>
              )}
              <Typography.Text type="secondary">
                {t('common.version')}: {agent.agentVersion ?? '—'}
              </Typography.Text>
              <Typography.Text type="secondary">
                {t('common.lastHeartbeat')}: {when(agent.lastSeenAtEpochMillis)}
              </Typography.Text>
            </Space>
          </Flex>
        ) : null}
      </div>

      {loading ? (
        <Card>
          <Spin description={t('common.loadingAgents')} />
        </Card>
      ) : agent === null ? (
        <Card>
          <Typography.Text type="secondary">{t('agents.detail.unread')}</Typography.Text>
        </Card>
      ) : (
        <>
          <div className="lp-detail-actions">
            <Can button="agents.revoke">
              <Popconfirm
                title={t('revoke.confirmTitle')}
                description={t('revoke.confirmBody')}
                okText={t('revoke.ok')}
                cancelText={t('common.rethink')}
                onConfirm={() => void onRevoke()}
              >
                <Button
                  size="small"
                  danger
                  disabled={agent.revokedAtEpochMillis !== null}
                  loading={revoking}
                >
                  {t('revoke.ok')}
                </Button>
              </Popconfirm>
            </Can>
          </div>
          <Tabs
            className="lp-page-tabs"
            activeKey={props.section}
            onChange={(key) => props.onSection(machineSectionOf(key))}
            destroyOnHidden
            items={[
              {
                key: 'overview',
                label: t('agents.section.overview'),
                children: <MachineOverview agent={agent} />,
              },
              {
                key: 'commands',
                label: t('agents.section.commands'),
                children: <MachineCommands agent={agent} report={props.report} />,
              },
              {
                key: 'services',
                label: t('agents.section.services'),
                children: <ServiceCard agent={agent} report={props.report} />,
              },
              {
                key: 'docker',
                label: t('agents.section.docker'),
                children: <DockerCard agent={agent} report={props.report} />,
              },
              {
                key: 'files',
                label: t('agents.section.files'),
                children: <FileBrowserCard agent={agent} report={props.report} />,
              },
              {
                key: 'transfers',
                label: t('agents.section.transfers'),
                children: <TransfersPanel agentId={agent.id} report={props.report} />,
              },
              {
                key: 'metrics',
                label: t('agents.section.metrics'),
                children: (
                  <Flex vertical gap={16}>
                    <MetricHistoryCard agent={agent} report={props.report} />
                  </Flex>
                ),
              },
            ]}
          />
        </>
      )}
    </>
  );
}
