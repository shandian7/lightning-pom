import { ArrowLeftOutlined, ReloadOutlined } from '@ant-design/icons';
import { Alert, Button, Card, Flex, Popconfirm, Space, Spin, Tabs, Tag, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import { isFailure, readAgent, revokeAgent, type Agent } from '../../api/api';
import { when } from '../../utils/time';
import { ReadStamp } from '../../hooks/useLiveRefresh';
import { t } from '../../i18n/i18n';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { Can } from '../../permissions/PermissionProvider';
import { DockerCard } from './docker/DockerCard';
import { FileBrowserCard } from './FileBrowserCard';
import { MachineCommands } from './MachineCommands';
import { MachineOverview } from './MachineOverview';
import { MetricHistoryCard } from './MetricHistoryCard';
import { ServiceCard } from './ServiceCard';
import { TransfersPanel } from '../transfers/TransfersPanel';
import { useReadFailure } from '../../hooks/useReadFailure';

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
  // The reporter is a fresh closure each render; the ref keeps the read effect from re-running on it.
  const readReporter = useRef(props.report('machine-detail'));
  readReporter.current = props.report('machine-detail');
  // Revoking is a write, and its refusal is the shell's business, not this card's.
  const onWriteFailure = props.report('machine-detail-write');
  const [agent, setAgent] = useState<Agent | null>(() =>
    props.initialAgent !== null && props.initialAgent.id === props.agentId
      ? props.initialAgent
      : null,
  );
  const [readFailure, setReadFailure] = useReadFailure();
  // A successful revoke changes a live machine's state; the header tag alone is easy to miss, so the
  // outcome is said once in words as well (the catalogue already had the sentence).
  const [revokedNotice, setRevokedNotice] = useState(false);
  const [loading, setLoading] = useState(agent === null);
  const [revoking, setRevoking] = useState(false);
  // The detail header used to have no age and no way to re-read it: the only refresh lived inside each
  // tab, so the machine's own record could be stale with nothing on screen saying so.
  const [lastReadAt, setLastReadAt] = useState<Date | null>(null);
  const attempted = useRef<string | null>(null);
  // A newer read supersedes an older one: the roster walk can overlap with a retry or a re-render.
  const readSeq = useRef(0);

  // The list already holds the row when the operator clicked it. A direct link has no row, so it walks the
  // roster pages once; either way the refreshed list can hand a newer copy of the same machine.
  useEffect(() => {
    if (props.initialAgent !== null && props.initialAgent.id === props.agentId) {
      setAgent(props.initialAgent);
      setLoading(false);
    }
  }, [props.agentId, props.initialAgent]);

  const readOne = useCallback(async () => {
    const seq = ++readSeq.current;
    setLoading(true);
    const answer = await readAgent(props.agentId);
    if (seq !== readSeq.current) {
      return;
    }
    setLoading(false);
    if (isFailure(answer)) {
      setReadFailure(answer);
      readReporter.current(escalatedFailure([answer]));
      setAgent(null);
      return;
    }
    readReporter.current(null);
    setReadFailure(null);
    setAgent(answer);
    setLastReadAt(new Date());
  }, [props.agentId, setReadFailure]);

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
    void readOne();
  }, [agent, props.agentId, readOne]);

  const onRevoke = async () => {
    if (agent === null) {
      return;
    }
    setRevoking(true);
    const answer = await revokeAgent(agent.id);
    setRevoking(false);
    if (isFailure(answer)) {
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setAgent(answer);
    setRevokedNotice(true);
  };

  return (
    <>
      {revokedNotice && agent !== null ? (
        <Alert
          type="success"
          style={{ marginBottom: 'var(--lp-space-3)' }}
          title={t('revoke.done', { name: agent.name })}
          description={
            agent.revokedAtEpochMillis === null
              ? undefined
              : t('revoke.doneBody', { at: when(agent.revokedAtEpochMillis) })
          }
        />
      ) : null}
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
                <Tag color="red">
                  {t('common.revokedAt', { at: when(agent.revokedAtEpochMillis) })}
                </Tag>
              ) : (
                <Tag color="green">{t('common.active')}</Tag>
              )}
              <Typography.Text type="secondary">
                {t('common.version')}: {agent.agentVersion ?? '—'}
              </Typography.Text>
              <Typography.Text type="secondary">
                {t('common.lastHeartbeat')}: {when(agent.lastSeenAtEpochMillis)}
              </Typography.Text>
              <ReadStamp lastReadAt={lastReadAt} stale={false} />
              <Button
                size="small"
                icon={<ReloadOutlined />}
                loading={loading}
                onClick={() => void readOne()}
              >
                {t('common.refresh')}
              </Button>
            </Space>
          </Flex>
        ) : null}
      </div>

      <InlineFailures
        failures={[readFailure]}
        onRetry={() => {
          attempted.current = props.agentId;
          void readOne();
        }}
      />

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
                okButtonProps={{ danger: true }}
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
