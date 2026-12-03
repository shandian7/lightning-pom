import { Tabs, Typography } from 'antd';
import type { Reporter } from '../components/FailureAlert';
import { scrollToTop } from '../utils/scroll';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { ChainCard } from './audit/ChainCard';
import { OpsCard } from './audit/OpsCard';
import { UsageCard } from './audit/UsageCard';

/**
 * The audit and operations screen: what the tenant looks like right now, how much of it is being used, and
 * what was done to make it that way.
 *
 * <p>The three answers are separate jobs - a health read of the tenant, a usage window, and the chain's own
 * order - so they are separate sections rather than one long scroll: an operator who came to follow a
 * sequence should not have to scroll past two summaries, and each section keeps its own failure slot. The
 * section is a screen-owned hash segment, so `#/audit/chain` can be linked and survives a reload.
 */
const SECTIONS = ['ops', 'usage', 'chain'] as const;
type Section = (typeof SECTIONS)[number];

function sectionOf(segment: string | undefined): Section {
  return (SECTIONS as readonly string[]).includes(segment ?? '') ? (segment as Section) : 'ops';
}

export function AuditScreen(props: { report: Reporter }) {
  const { segments, navigate } = useHashRoute('audit');
  const section = sectionOf(segments[1]);
  const select = (next: string) => {
    navigate(next, true);
    scrollToTop();
  };

  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.audit')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('nav.audit')}
          </Typography.Title>
        </div>
      </div>
      <Tabs
        className="lp-page-tabs"
        activeKey={section}
        onChange={select}
        // A hidden section keeps polling through its own live-refresh hook, and a monitoring tab that is not
        // on screen has no business reading. Unmounting also means the operator sees a fresh read when they
        // come back, which is what a tab named "audit chain" promises.
        destroyOnHidden
        items={[
          {
            key: 'ops',
            label: t('audit.tabs.ops'),
            children: <OpsCard report={props.report} />,
          },
          {
            key: 'usage',
            label: t('audit.tabs.usage'),
            children: <UsageCard report={props.report} />,
          },
          {
            key: 'chain',
            label: t('audit.tabs.chain'),
            children: <ChainCard report={props.report} />,
          },
        ]}
      />
    </>
  );
}
