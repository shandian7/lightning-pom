import { Alert, Button, Drawer, Grid, Layout, Result, Spin } from 'antd';
import { useEffect, useMemo, useRef, type MouseEvent } from 'react';
import type { Failure, Principal } from '../api/api';
import { useFocusableTableScroll } from '../hooks/useFocusableTableScroll';
import { useTabVisibility } from '../hooks/useTabVisibility';
import { useRailCollapsed } from '../hooks/useRailCollapsed';
import { useRailStatus } from '../hooks/useRailStatus';
import { t } from '../i18n/i18n';
import { scrollElementIntoView } from '../utils/scroll';
import { usePermissions } from '../permissions/PermissionProvider';
import { PreferenceScopeProvider } from '../preferences/PreferenceScope';
import { ScreenOutlet } from '../screens/ScreenOutlet';
import { TABS, type Tab } from '../tabs';
import { ConsoleMenu } from './ConsoleMenu';
import { FailureAlerts } from './FailureAlerts';
import type { Reporter } from './FailureAlert';
import { MeCard } from './MeCard';
import { RailPane } from './RailPane';
import { TenantSwitcher } from './TenantSwitcher';

const WIDE_TAB_LIST = [
  'home',
  'ai',
  'agents',
  'assets',
  'scripts',
  'builds',
  'pipelines',
  'registries',
  'alerts',
  'audit',
  'org',
];

/** Charts and wide tables get the wider canvas; the account screen stays on the reading measure. The
 *  pipeline list is a table and its detail pages hold a graph, so a 1200px column leaves more empty margin
 *  than it has data. */
const WIDE_TABS = new Set<string>(WIDE_TAB_LIST);

/**
 * The signed-in shell: the menu on the left, the alert region and the selected screen on the right. Which
 * screen renders is the outlet's decision; this component only places the two halves of the work console.
 *
 * The shell is where the console's one responsiveness ladder lives. Down to 992px nothing moves. Below it
 * the sidebar drops its labels and keeps the icons; below 768px the sidebar is gone entirely and the same
 * navigation arrives in a drawer that the header's hamburger opens - the drawer state itself lives in the
 * shell above this one, because the hamburger is the header's and the drawer is the console's.
 */
export function WorkConsole(props: {
  who: Principal;
  tab: Tab;
  /** Full fragment; a screen's sub-route is also a focus change for keyboard and screen readers. */
  routeKey: string;
  onSelectTab: (next: Tab, replace?: boolean) => void;
  /** Bumped when the platform came back, so the screen on display refetches instead of showing pre-restart data. */
  revision: number;
  /** The console is waiting for a platform that stopped answering; see `components/FailureAlerts`. */
  reconnecting: boolean;
  failures: Record<string, Failure>;
  oidcBound: boolean;
  onDismissOidcBound: () => void;
  report: Reporter;
  onTenantChanged: () => Promise<void>;
  onSignOut: () => Promise<void>;
  navOpen: boolean;
  onNavClose: () => void;
}) {
  // The provider lives above the shell (see `App`), so the header and the console read one permission
  // snapshot. Keeping a second one here would fetch the same answer twice and let the two drift.
  return <ConsoleBody {...props} />;
}

function ConsoleBody(props: {
  who: Principal;
  tab: Tab;
  routeKey: string;
  onSelectTab: (next: Tab, replace?: boolean) => void;
  /** Bumped when the platform came back, so the screen on display refetches instead of showing pre-restart data. */
  revision: number;
  /** The console is waiting for a platform that stopped answering; see `components/FailureAlerts`. */
  reconnecting: boolean;
  failures: Record<string, Failure>;
  oidcBound: boolean;
  onDismissOidcBound: () => void;
  report: Reporter;
  onTenantChanged: () => Promise<void>;
  onSignOut: () => Promise<void>;
  navOpen: boolean;
  onNavClose: () => void;
}) {
  // The two flags read off Ant Design's breakpoint observer: `undefined` means the observer has not
  // reported yet, which keeps the desktop shape for the first paint the way the e2e viewport expects it.
  // The hook sits above the early returns - a hook after a conditional exit would reorder the calls.
  const screens = Grid.useBreakpoint();
  const narrow = screens.md === false; // below 768: no sidebar at all, the drawer carries the nav
  const compact = screens.lg === false; // below 992: the sidebar keeps its icons but drops its labels
  const permissions = usePermissions();
  const canOpen = useTabVisibility(permissions);
  const hasPermissions = permissions.permissions !== null;
  const visible = (tab: Tab) => canOpen(tab);
  // The rail's ambient dots and its own collapse choice - both live here so the rail and the phone
  // drawer share one fetch and one preference.
  const railStatus = useRailStatus();
  const { collapsed: railCollapsed, toggle: toggleRailCollapsed } = useRailCollapsed();
  const preferenceScope = useMemo(
    () => ({ userId: props.who.id, tenant: props.who.tenant }),
    [props.who.id, props.who.tenant],
  );

  // Switching tabs replaces the whole content subtree. Without moving focus with it, a keyboard or
  // screen-reader operator stays on the menu item and the new screen announces nothing.
  const contentRef = useRef<HTMLElement>(null);
  useFocusableTableScroll();
  useEffect(() => {
    contentRef.current?.focus({ preventScroll: true });
  }, [props.tab, props.routeKey]);

  // The skip link focuses the content region directly. Following the href would write `#lp-main` into the
  // fragment, and the router reads every fragment as a screen name - the jump would bounce to Home.
  const skipToContent = (event: MouseEvent<HTMLButtonElement>) => {
    event.preventDefault();
    const main = contentRef.current;
    if (main === null) {
      return;
    }
    main.focus({ preventScroll: true });
    scrollElementIntoView(main, { block: 'start' });
  };

  // The URL fragment is not an authorization, but a hidden page should not be the landing screen either.
  // A fallback is a replacement, not a push: otherwise Back returns to the denied fragment and bounces again.
  useEffect(() => {
    if (!permissions.loaded || !hasPermissions || canOpen(props.tab)) {
      return;
    }
    const first = TABS.find((tab) => canOpen(tab));
    if (first !== undefined) {
      props.onSelectTab(first, true);
    }
  }, [permissions.loaded, hasPermissions, props.tab, props.onSelectTab, canOpen]);

  // The permission read is the console's own gate, so its refusal travels into the console's one alert
  // region: a platform that cannot answer must not look like an account that may not look. `unreachable`
  // also drives the reconnect wait, which is what turns the failure into a banner and a retry.
  useEffect(() => {
    const owner = props.report('permissions');
    owner(
      permissions.loaded && permissions.permissions === null && permissions.failure !== null
        ? permissions.failure
        : null,
    );
  }, [permissions.failure, permissions.loaded, permissions.permissions, props.report]);

  if (!permissions.loaded) {
    return (
      <Layout.Content className="lp-content lp-standby">
        <Spin description={t('permission.loading')} />
      </Layout.Content>
    );
  }

  if (permissions.failed || permissions.permissions === null) {
    // The alert region and the reconnect banner stay: the reason this page is closed is exactly what the
    // operator needs to read, and a bare 403 would make an outage indistinguishable from a refusal.
    return (
      <Layout className="lp-console">
        <Layout.Content className="lp-content">
          <div className="lp-page">
            <FailureAlerts
              failures={props.failures}
              report={props.report}
              reconnecting={props.reconnecting}
            />
            <Result
              status="403"
              title={t('permission.unavailable')}
              extra={
                <Button type="primary" onClick={() => void permissions.reload()}>
                  {t('common.refresh')}
                </Button>
              }
            />
          </div>
        </Layout.Content>
      </Layout>
    );
  }

  return (
    <Layout className="lp-console">
      {/* The first tab stop: a keyboard operator jumps straight past the navigation to the screen on
          display, and the target is the content region below. */}
      {/* A button, not an anchor: the target is focused in place, so there is no navigation for an href
          to name (and Biome's a11y rule agrees). */}
      <button type="button" className="lp-skip-link" onClick={skipToContent}>
        {t('nav.skipToContent')}
      </button>
      {narrow ? null : (
        <RailPane
          selected={props.tab}
          onSelect={props.onSelectTab}
          visible={visible}
          compact={compact}
          tenant={props.who.tenant}
          report={props.report}
          onTenantChanged={props.onTenantChanged}
          who={props.who}
          onSignOut={props.onSignOut}
          status={railStatus}
          manuallyCollapsed={railCollapsed}
          onToggleCollapsed={toggleRailCollapsed}
        />
      )}
      <Layout.Content
        ref={contentRef}
        id="lp-main"
        tabIndex={-1}
        className={`lp-content ${WIDE_TABS.has(props.tab) ? 'lp-content--wide' : ''}`}
      >
        <div className="lp-page">
          {props.oidcBound ? (
            <Alert
              type="success"
              showIcon
              closable
              title={t('me.oidc.boundNotice')}
              onClose={props.onDismissOidcBound}
              className="lp-alert-block"
            />
          ) : null}
          <FailureAlerts
            failures={props.failures}
            report={props.report}
            reconnecting={props.reconnecting}
          />
          <PreferenceScopeProvider value={preferenceScope}>
            <ScreenOutlet
              key={props.revision}
              tab={props.tab}
              who={props.who}
              report={props.report}
              onTenantChanged={props.onTenantChanged}
              onSignOut={props.onSignOut}
            />
          </PreferenceScopeProvider>
        </div>
      </Layout.Content>
      {narrow ? (
        <Drawer
          className="lp-drawer"
          open={props.navOpen}
          onClose={props.onNavClose}
          placement="left"
          size={232}
          title={t('nav.drawerTitle')}
        >
          <TenantSwitcher
            tenant={props.who.tenant}
            compact={false}
            report={props.report}
            onTenantChanged={props.onTenantChanged}
          />
          <ConsoleMenu
            selected={props.tab}
            onSelect={(tab) => {
              props.onSelectTab(tab);
              props.onNavClose();
            }}
            visible={visible}
            status={railStatus}
          />
          <div className="lp-drawer-foot">
            <MeCard who={props.who} onSignOut={props.onSignOut} />
          </div>
        </Drawer>
      ) : null}
    </Layout>
  );
}
