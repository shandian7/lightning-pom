// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Flex, Select, Space, Spin, Typography } from 'antd';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { isFailure, listAgents, type Agent } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { UpgradePanel } from '../agents/UpgradePanel';
import { useReadFailure } from '../../hooks/useReadFailure';

/** The picker loads the tenant's roster a page at a time, bounded so a huge fleet cannot spin forever. */
const PAGE_SIZE = 100;
const MAX_PAGES = 20;
const PAGE_BATCH_SIZE = 3;

/**
 * The agent half of the upgrade screen: pick a machine, then drive its signed self-upgrade. The machine page
 * used to be this panel's only home and it named the machine in its own header; here the picker is the
 * naming, which is what makes one screen serve a whole tenant instead of one machine at a time.
 */
export function AgentUpgradeCard() {
  const onFailure = useReport('upgrades.agent');
  const [agents, setAgents] = useState<Agent[] | null>(null);
  const [total, setTotal] = useState<number | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(true);
  const [selectedId, setSelectedId] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    const first = await listAgents(1, PAGE_SIZE);
    if (isFailure(first)) {
      setLoading(false);
      setReadFailure(first);
      onFailure(escalatedFailure([first]));
      return;
    }
    let all = [...first.records];
    setAgents(all);
    setTotal(first.total);
    const pages = Math.min(first.pages, MAX_PAGES);
    for (let start = 2; start <= pages; start += PAGE_BATCH_SIZE) {
      const requests = [];
      for (
        let current = start;
        current < Math.min(start + PAGE_BATCH_SIZE, pages + 1);
        current += 1
      ) {
        requests.push(listAgents(current, PAGE_SIZE));
      }
      const batch = await Promise.all(requests);
      const nextRecords: Agent[] = [];
      for (const answer of batch) {
        if (isFailure(answer)) {
          setLoading(false);
          setReadFailure(answer);
          onFailure(escalatedFailure([answer]));
          return;
        }
        nextRecords.push(...answer.records);
      }
      all = all.concat(nextRecords);
      setAgents(all);
    }
    setLoading(false);
    setReadFailure(null);
    onFailure(null);
  }, [onFailure, setReadFailure]);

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
      <InlineFailures failures={[readFailure]} onRetry={() => void load()} />
      <Flex align="center" gap={12} wrap>
        <Select
          style={{ minWidth: 300 }}
          aria-label={t('upgrade.agentPicker.placeholder')}
          showSearch={{
            filterOption: (input, option) =>
              String(option?.label ?? '')
                .toLowerCase()
                .includes(input.toLowerCase()),
          }}
          allowClear
          placeholder={t('upgrade.agentPicker.placeholder')}
          loading={loading}
          options={options}
          value={selectedId}
          onChange={(value) => setSelectedId(typeof value === 'string' ? value : null)}
        />
        <Button icon={<ReloadOutlined />} loading={loading} onClick={() => void load()}>
          {t('common.refresh')}
        </Button>
      </Flex>
      {agents !== null && loading ? (
        <Typography.Text type="secondary">
          {t('upgrade.agentPicker.loadedCount', {
            shown: agents.length,
            total: total ?? agents.length,
            limit: MAX_PAGES * PAGE_SIZE,
          })}
        </Typography.Text>
      ) : null}
      {!loading && agents !== null && total !== null && total > agents.length ? (
        // The picker stops at MAX_PAGES; once the read settles the count stays visible, so the operator
        // knows the roster on offer is a capped prefix and the rest is reachable only by narrowing the fleet.
        <Typography.Text type="secondary">
          {t('upgrade.agentPicker.capped', { shown: agents.length, total })}
        </Typography.Text>
      ) : null}
      {loading ? (
        <Spin description={t('common.loadingAgents')} />
      ) : selected === null ? (
        <Typography.Text type="secondary">
          {agents !== null && agents.length === 0
            ? t('upgrade.agentPicker.empty')
            : t('upgrade.agentPicker.hint')}
        </Typography.Text>
      ) : (
        <UpgradePanel agent={selected} />
      )}
    </Space>
  );
}
