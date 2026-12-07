import { Card, Result, Tabs } from 'antd';
import { useCallback, useState } from 'react';
import type { Reporter } from '../components/FailureAlert';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import { scrollToTop } from '../utils/scroll';
import { AgentUpgradeCard } from './upgrades/AgentUpgradeCard';
import { UpdateCheckCard } from './upgrades/UpdateCheckCard';
import { UpgradeJobsCard } from './upgrades/UpgradeJobsCard';
import { ScreenHead } from '../components/ScreenHead';

const UPGRADE_SECTIONS = ['platform', 'agent'] as const;
type UpgradeSection = (typeof UPGRADE_SECTIONS)[number];

function upgradeSectionOf(value: string | undefined): UpgradeSection {
  return (UPGRADE_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as UpgradeSection)
    : 'platform';
}

/**
 * The one home for both upgrades, reached from the header's upgrade menu. It is two sections because the two
 * are not the same power: the platform half belongs to a platform administrator, the agent half to whoever may
 * revoke a machine. A section the caller may not use is not rendered at all, so the screen never offers a card
 * the control plane would refuse.
 */
export function UpgradesScreen(props: { report: Reporter }) {
  const { segments, navigate } = useHashRoute('upgrades');
  const permissions = usePermissions();
  // Bumped when the check card starts an upgrade, so the progress card re-reads and picks the job up. The
  // card only polls while a job is in flight, and at mount nothing was.
  const [started, setStarted] = useState(0);
  const onStarted = useCallback(() => setStarted((count) => count + 1), []);
  const sections = [
    {
      key: 'platform' as const,
      label: t('upgrade.section.platform'),
      show: permissions.permissions?.platformAdmin === true,
      children: <UpgradeJobsCard target="PLATFORM" report={props.report} refresh={started} />,
    },
    {
      key: 'agent' as const,
      label: t('upgrade.section.agent'),
      show: permissions.canButton('agents.revoke'),
      children: (
        <>
          <UpgradeJobsCard target="AGENT" report={props.report} />
          <div style={{ height: 16 }} />
          <AgentUpgradeCard report={props.report} />
        </>
      ),
    },
  ].filter((section) => section.show);

  const select = useCallback(
    (next: string) => {
      navigate(upgradeSectionOf(next), true);
      scrollToTop();
    },
    [navigate],
  );

  if (sections.length === 0) {
    return <Result status="403" title={t('upgrade.denied')} />;
  }
  const requested = upgradeSectionOf(segments[1]);
  const active = sections.some((section) => section.key === requested)
    ? requested
    : (sections[0]?.key ?? 'platform');
  return (
    <>
      <ScreenHead code="shell.code.upgrades" title="nav.upgrades" />
      <Card title={t('upgrade.title')}>
        {/* The read is only useful to a platform administrator: it names the platform's own version. An
          operator who may only revoke machines sees the agent section, which is the half they can act on. */}
        {permissions.permissions?.platformAdmin === true ? (
          <div style={{ marginBottom: 'var(--lp-space-4)' }}>
            <UpdateCheckCard report={props.report} onStarted={onStarted} />
          </div>
        ) : null}
        <Tabs
          className="lp-page-tabs"
          activeKey={active}
          onChange={select}
          items={sections.map((section) => ({
            key: section.key,
            label: section.label,
            children: section.children,
          }))}
        />
      </Card>
    </>
  );
}
