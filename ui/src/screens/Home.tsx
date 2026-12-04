import { Tabs } from 'antd';
import { useEffect, type ReactNode } from 'react';
import { InlineFailures } from '../components/InlineFailures';
import type { Reporter } from '../components/FailureAlert';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { scrollToTop } from '../utils/scroll';
import { AttentionList } from './home/AttentionList';
import { ChartsPanel } from './home/ChartsPanel';
import { HomeHeader } from './home/HomeHeader';
import { pageOf, windowOf, type HomePage } from './home/model';
import { OverviewPanel } from './home/OverviewPanel';
import { useHomeSummary } from './home/useHomeSummary';

/**
 * The console's front page: what needs attention now, and then the tenant's shape.
 *
 * <p>The page leads with the only urgent question - is anything wrong - and puts the charts behind a second
 * tab. The first read is six aggregates, not two hundred-row lists: a summary's cost must not grow with how
 * much history a tenant has accumulated.
 *
 * <p>The window and the tab are hash segments (`#/home/30/charts`), so a hand-over link carries both, and
 * the page survives a reload on the tab an operator was reading. This container owns those segments and the
 * aggregate reads; the panels below only render the data they receive.
 */
export function HomeScreen(props: { report: Reporter }) {
  const { segments, navigate } = useHashRoute('home');
  const windowDays = windowOf(segments[1]);
  const page = pageOf(segments[2]);
  const { data, refresh, lastReadAt, stale } = useHomeSummary(windowDays, props.report);

  // A one-segment link from before this page had tabs stays valid, and a typo lands on the overview rather
  // than an empty body; either way the address bar is repaired to name the tab that is actually on screen.
  useEffect(() => {
    if (segments[2] !== page) {
      navigate(`${windowDays}/${page}`, true);
    }
  }, [segments, navigate, page, windowDays]);

  const selectPage = (next: string) => {
    navigate(`${windowDays}/${pageOf(next)}`, true);
    scrollToTop();
  };

  const selectWindow = (days: number) => {
    navigate(`${days}/${page}`, true);
    scrollToTop();
  };

  const panelProps = {
    loading: data.loading,
    summary: data.summary,
    alertSummary: data.alertSummary,
  };

  const items: { key: HomePage; label: string; children: ReactNode }[] = [
    {
      key: 'overview',
      label: t('home.tabs.overview'),
      children: (
        <OverviewPanel
          {...panelProps}
          usage={data.usage}
          chain={data.chain}
          entries={data.entries}
        />
      ),
    },
    {
      key: 'charts',
      label: t('home.tabs.charts'),
      children: (
        <ChartsPanel
          {...panelProps}
          windowDays={windowDays}
          usage={data.usage}
          labels={data.labels}
        />
      ),
    },
  ];

  return (
    <>
      <HomeHeader
        windowDays={windowDays}
        loading={data.loading}
        lastReadAt={lastReadAt}
        stale={stale}
        onWindowChange={selectWindow}
        onRefresh={refresh}
      />

      <InlineFailures failures={Object.values(data.readFailures)} onRetry={() => void refresh()} />

      <AttentionList
        loading={data.loading}
        summary={data.summary}
        alertSummary={data.alertSummary}
        chain={data.chain}
        readFailures={data.readFailures}
      />

      <Tabs
        className="lp-page-tabs"
        activeKey={page}
        onChange={selectPage}
        destroyOnHidden
        items={items}
      />
    </>
  );
}
