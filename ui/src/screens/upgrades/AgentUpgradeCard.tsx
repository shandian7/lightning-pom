import { ReloadOutlined } from '@ant-design/icons';
import { Button, Flex, Select, Space, Spin, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { isFailure, listAgents, type Agent } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { UpgradePanel } from '../agents/UpgradePanel';

/** The picker loads the tenant's roster a page at a time, bounded so a huge fleet cannot spin forever. */
const PAGE_SIZE = 100;
const MAX_PAGES = 20;

/**
 * The agent half of the upgrade screen: pick a machine, then drive its signed self-upgrade. The machine page
 * used to be this panel's only home and it named the machine in its own header; here the picker is the
 * naming, which is what makes one screen serve a whole tenant instead of one machine at a time.
 */
export function AgentUpgradeCard(props: { report: Reporter }) {
  const onFailure = props.report('upgrades.agent');
  const [agents, setAgents] = useState<Agent[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [selectedId, setSelectedId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    const first = await listAgents(1, PAGE_SIZE);
    if (isFailure(first)) {
      setLoading(false);
      onFailure(first);
      return;
    }
    let all = first.records;
    const pages = Math.min(first.pages, MAX_PAGES);
    for (let current = 2; current <= pages; current += 1) {
      const next = await listAgents(current, PAGE_SIZE);
      if (isFailure(next)) {
        onFailure(next);
        break;
      }
      all = all.concat(next.records);
    }
    setAgents(all);
    setLoading(false);
    onFailure(null);
  }, [onFailure]);

  useEffect(() => {
    void load();
  }, [load]);

  const options = useMemo(
    () =>
      (agents ?? []).map((agent) => ({
        value: agent.id,
        label: `${agent.name} · ${agent.agentVersion ?? '—'}`,
      })),
    [agents],
  );

  const selected = agents?.find((agent) => agent.id === selectedId) ?? null;

  return (
    <Space orientation="vertical" size={16} style={{ width: '100%' }}>
      <Flex align="center" gap={12} wrap>
        <Select
          style={{ minWidth: 300 }}
          showSearch
          allowClear
          placeholder={t('upgrade.agentPicker.placeholder')}
          loading={loading}
          options={options}
          value={selectedId}
          onChange={(value) => setSelectedId(typeof value === 'string' ? value : null)}
          filterOption={(input, option) =>
            String(option?.label ?? '')
              .toLowerCase()
              .includes(input.toLowerCase())
          }
        />
        <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void load()}>
          {t('common.refresh')}
        </Button>
      </Flex>
      {loading ? (
        <Spin description={t('common.loadingAgents')} />
      ) : selected === null ? (
        <Typography.Text type="secondary">
          {agents !== null && agents.length === 0
            ? t('upgrade.agentPicker.empty')
            : t('upgrade.agentPicker.hint')}
        </Typography.Text>
      ) : (
        <UpgradePanel agent={selected} report={props.report} />
      )}
    </Space>
  );
}
