import { ReloadOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { Button, Flex, Popconfirm, Space, Typography } from 'antd';
import type { TableProps } from 'antd';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  agentUpgradeTarget,
  isFailure,
  listAgentUpgrades,
  precheckAgentUpgrade,
  startAgentUpgrade,
  type Agent,
  type AgentUpgrade,
  type AgentUpgradeTarget,
} from '../../api/api';
import { EnumTag } from '../../components/EnumTag';
import type { Reporter } from '../../components/FailureAlert';
import { ReadableTable } from '../../components/ReadableTable';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { when } from '../../utils/time';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * One machine's signed self-upgrade: the version to move to, the precheck that says whether the package is
 * ready, the start, and the ledger of what this machine has already been through.
 *
 * <p>It renders its own body and no card, because the upgrade screen is now its only home and that screen
 * already supplies the frame (and the section tab that names it). The machine page used to wrap this in a
 * card of its own; with that tab gone, a second frame would only double the borders.
 */
export function UpgradePanel(props: { agent: Agent; report: Reporter }) {
  const { agent } = props;
  // The reporter is a fresh closure each render; the ref keeps the load effect from looping on it.
  const readReporter = useRef(props.report('agent-upgrade'));
  readReporter.current = props.report('agent-upgrade');
  // The precheck and the start are writes: their refusals stay with the shell.
  const onWriteFailure = props.report('agent-upgrade-write');
  const [rows, setRows] = useState<AgentUpgrade[] | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [target, setTarget] = useState<AgentUpgradeTarget | null>(null);
  const [loading, setLoading] = useState(false);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    const answer = await listAgentUpgrades(agent.id);
    setLoading(false);
    if (isFailure(answer)) {
      setReadFailure(answer);
      readReporter.current(escalatedFailure([answer]));
      return;
    }
    setReadFailure(null);
    readReporter.current(null);
    setRows(answer);
  }, [agent.id, setReadFailure]);

  useEffect(() => {
    void load();
  }, [load]);

  // The target is the channel's newest agent release. A read that cannot answer (no channel, no agent
  // package) leaves it null rather than blocking the upgrade button: the precheck still gives the reason.
  useEffect(() => {
    let cancelled = false;
    void agentUpgradeTarget(agent.id).then((answer) => {
      if (!cancelled && !isFailure(answer)) {
        setTarget(answer);
      }
    });
    return () => {
      cancelled = true;
    };
  }, [agent.id]);

  const start = async () => {
    setBusy(true);
    // The target version is the channel's newest agent release. The platform checks the version and the
    // signature before any byte moves, and the operator only ever sees one action.
    const checked = await precheckAgentUpgrade(agent.id);
    if (isFailure(checked)) {
      setBusy(false);
      onWriteFailure(checked);
      return;
    }
    const answer = await startAgentUpgrade(agent.id, checked.id);
    setBusy(false);
    if (isFailure(answer)) {
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    await load();
  };

  const columns: TableProps<AgentUpgrade>['columns'] = useMemo(
    () => [
      { title: t('system.agentUpgrade.from'), dataIndex: 'fromVersion', key: 'fromVersion' },
      { title: t('system.agentUpgrade.to'), dataIndex: 'toVersion', key: 'toVersion' },
      {
        title: t('common.status'),
        dataIndex: 'status',
        key: 'status',
        render: (status: string) => (
          <EnumTag
            domain="upgradeStatus"
            value={status}
            color={status === 'SUCCEEDED' ? 'green' : status === 'FAILED' ? 'red' : 'blue'}
          />
        ),
      },
      {
        title: t('system.agentUpgrade.detail'),
        dataIndex: 'detail',
        key: 'detail',
        ellipsis: true,
      },
      {
        title: t('system.agentUpgrade.updated'),
        dataIndex: 'updatedAtEpochMillis',
        key: 'updatedAt',
        render: (at: string) => when(at),
      },
    ],
    [t, when],
  );

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary">
        {t('system.agentUpgrade.explainer')}
      </Typography.Paragraph>
      <Space size={8} wrap>
        <Typography.Text type="secondary">
          {t('system.agentUpgrade.current')}: {agent.agentVersion ?? '—'}
          {target === null ? '' : ` → ${target.version}`}
        </Typography.Text>
        <Can button="agents.revoke">
          <Popconfirm
            title={t('system.agentUpgrade.startConfirm')}
            description={t('system.agentUpgrade.startConfirmBody')}
            okText={t('system.agentUpgrade.start')}
            cancelText={t('common.rethink')}
            okButtonProps={{ danger: true }}
            onConfirm={() => void start()}
          >
            <Button danger icon={<ThunderboltOutlined />} loading={busy}>
              {t('system.agentUpgrade.start')}
            </Button>
          </Popconfirm>
        </Can>
      </Space>
      <Flex justify="flex-end">
        <Button
          size="small"
          icon={<ReloadOutlined />}
          loading={loading}
          onClick={() => void load()}
        >
          {t('common.refresh')}
        </Button>
      </Flex>
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      {rows === null ? null : (
        <ReadableTable
          tableId="agent-upgrade-jobs"
          rowKey="id"
          size="small"
          pagination={false}
          columns={columns}
          reading={rows}
          emptyText={t('system.agentUpgrade.empty')}
          scroll={{ x: 620 }}
        />
      )}
    </Space>
  );
}
