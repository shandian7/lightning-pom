// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp, ConfigProvider, Layout, Spin } from 'antd';
import enUS from 'antd/locale/en_US';
import zhCN from 'antd/locale/zh_CN';
import { useCallback, useEffect, useState } from 'react';
import { AppHeader } from './components/AppHeader';
import { FailureReporterProvider } from './components/FailureReporter';
import { WorkConsole } from './components/WorkConsole';
import { useReconnect } from './hooks/useReconnect';
import { useSessionMachine } from './hooks/useSessionMachine';
import { t, useUiLocale, type Locale, type MessageKey } from './i18n/i18n';
import { PermissionProvider } from './permissions/PermissionProvider';
import { SignInGate } from './screens/SignInGate';
import { themeTokens, useUiTheme, type TextScale } from './theme';
import { type Tab, tabFromHash, routeFromHash } from './tabs';

export { TABS, tabFromHash } from './tabs';
export type { Tab } from './tabs';

/** Each screen's own name for the document title. */
const TAB_TITLE: Record<Tab, MessageKey> = {
  home: 'nav.home',
  ai: 'nav.ai',
  mcp: 'nav.mcp',
  kb: 'nav.kb',
  agents: 'nav.agents',
  assets: 'nav.assets',
  scripts: 'nav.scripts',
  builds: 'nav.builds',
  pipelines: 'nav.pipelines',
  registries: 'nav.registries',
  alerts: 'nav.alerts',
  audit: 'nav.audit',
  org: 'nav.org',
  upgrades: 'upgrade.menu',
  system: 'nav.system',
  me: 'nav.me',
};

/**
 * The console's assembly, and nothing else: the theme and language providers around one session, a header
 * that is drawn for every stage, and the two surfaces a session can be on - the sign-in gate with its cards,
 * or the work console with its menu and screen. The session state machine lives in `useSessionMachine`, the
 * work console in `components/WorkConsole`, and which screen renders is `screens/ScreenOutlet`'s decision.
 * What stays here is the one piece of routing the shell owns: the tab, and the URL fragment that names it.
 */
export function App() {
  const { mode, algorithm, toggle, textScale, setScale, highContrast } = useUiTheme();
  const { locale, setLocale } = useUiLocale();
  const contrast = themeTokens(mode, highContrast);

  return (
    <ConfigProvider
      theme={{
        ...(algorithm === undefined ? {} : { algorithm }),
        token: { borderRadius: 6, ...contrast.token },
        ...(contrast.components === undefined ? {} : { components: contrast.components }),
      }}
      locale={locale === 'zh' ? zhCN : enUS}
    >
      <AntApp>
        <Console
          mode={mode}
          onToggleTheme={toggle}
          locale={locale}
          onSetLocale={setLocale}
          textScale={textScale}
          onSetTextScale={setScale}
        />
      </AntApp>
    </ConfigProvider>
  );
}

function Console(props: {
  mode: 'light' | 'dark';
  onToggleTheme: () => void;
  locale: Locale;
  onSetLocale: (next: Locale) => void;
  textScale: TextScale;
  onSetTextScale: (next: TextScale) => void;
}) {
  const machine = useSessionMachine();
  /**
   * The count is not a value any screen reads: it is the identity of the console's data. Bumping it after a
   * reconnect remounts the screen, which is the one way this shell can say "everything you were showing is
   * from before the restart" without teaching every read about restarts.
   */
  const [revision, setRevision] = useState(0);
  const reconnect = useReconnect({
    failures: machine.failures,
    onRecovered: () => {
      machine.clearUnreachable();
      // "Reachable" is not "signed in": the first probe may have been lost to the restart, so replay it. A
      // tab that still holds its session returns to its screen instead of the gate asking for the password.
      void machine.onReconnected();
      setRevision((count) => count + 1);
    },
  });
  const { screen } = machine;
  // A completed bind lands on `/?oidc=bound` with no fragment: the account screen is where its card lives,
  // so the landing tab is the one place the success can be read next to the door that caused it.
  const [tab, setTab] = useState<Tab>(() =>
    new URLSearchParams(window.location.search).get('oidc') === 'bound'
      ? 'me'
      : tabFromHash(window.location.hash),
  );
  // The full fragment, not just the tab: a screen's sub-route also changes what the operator is
  // reading, so it belongs in the title and in the content region's focus move.
  const [hash, setHash] = useState(() => window.location.hash);
  // The nav drawer belongs to the signed-in stage: below 768px the console has no sidebar left to show,
  // so the header carries the only way in. Dropping the session must drop the open drawer with it, or
  // the next sign-in would arrive with the navigation already spread over the gate.
  const [navOpen, setNavOpen] = useState(false);
  useEffect(() => {
    if (screen.stage !== 'signedIn') {
      setNavOpen(false);
    }
  }, [screen.stage]);
  const closeNav = useCallback(() => setNavOpen(false), []);

  useEffect(() => {
    const sync = () => {
      setTab(tabFromHash(window.location.hash));
      setHash(window.location.hash);
    };
    window.addEventListener('hashchange', sync);
    return () => window.removeEventListener('hashchange', sync);
  }, []);

  // The tab is part of the document's identity: browser history, tabs and bookmarks all lean on the
  // title, and every screen used to share the console's one name. The locale re-runs this so a language
  // switch never leaves a stale title behind.
  useEffect(() => {
    // Before a session there is no screen to name: the tab still defaults to home, and titling the
    // sign-in gate "首页 · LightningPom 控制台" reads as a routing bug in the browser chrome.
    if (screen.stage !== 'signedIn') {
      document.title = t('app.title');
      return;
    }
    let titleKey: MessageKey = TAB_TITLE[tab];
    if (tab === 'pipelines') {
      const segments = routeFromHash(hash);
      const listRoute = segments[1] === 'list';
      const runRoute = segments[1] === 'runs';
      const detail = listRoute ? segments[5] : segments[1];
      const run = listRoute ? segments[6] : segments[3];
      if ((runRoute && segments[2] !== undefined) || (listRoute && run !== undefined)) {
        titleKey = 'pipelines.titleRun';
      } else if (
        detail !== undefined &&
        !['templates', 'grants', 'admission', 'list'].includes(detail)
      ) {
        titleKey = 'pipelines.titleDetail';
      }
    }
    document.title = `${t(titleKey)} · ${t('app.title')}`;
  }, [tab, hash, props.locale, screen.stage]);

  const clearFailures = machine.clearFailures;
  const onSelectTab = useCallback(
    (next: Tab, replace = false) => {
      setTab(next);
      if (replace) {
        window.history.replaceState(null, '', `#/${next}`);
      } else {
        window.location.hash = `/${next}`;
      }
      clearFailures();
    },
    [clearFailures],
  );
  // The permission snapshot is read by the header as well as the console, so it wraps both. Keyed by the
  // tenant: a tenant switch must refetch rather than carry the old tenant's grants into the new one. Before
  // a session there is no tenant to ask about, so the shell stays renderable without a snapshot.
  const who = 'who' in screen ? screen.who : null;
  const shell = (
    <FailureReporterProvider report={machine.report}>
      <Layout className="lp-shell">
        <AppHeader
          mode={props.mode}
          onToggleTheme={props.onToggleTheme}
          locale={props.locale}
          onSetLocale={props.onSetLocale}
          textScale={props.textScale}
          onSetTextScale={props.onSetTextScale}
          {...(screen.stage === 'signedIn' ? { onOpenMenu: () => setNavOpen(true) } : {})}
        />

        {screen.stage === 'checking' ? (
          // Mirror SignInGate's outer grid and brand-panel min-height so switching from the session
          // probe to the sign-in card does not reflow the page body (measured CLS shift before this).
          <Layout.Content className="lp-gate lp-gate--split" aria-busy="true">
            <div className="lp-gate-split">
              <div className="lp-gate-brand-panel" aria-hidden="true" />
              <div className="lp-gate-inner">
                <Spin description={t('app.checkingSession')} />
              </div>
            </div>
          </Layout.Content>
        ) : null}

        {screen.stage !== 'checking' && screen.stage !== 'signedIn' ? (
          <SignInGate
            screen={screen}
            busy={machine.busy}
            inviteCode={machine.inviteCode}
            lastTenant={machine.lastTenant}
            reconnecting={reconnect.reconnecting}
            failures={machine.failures}
            onSignIn={machine.onSignIn}
            onAcceptInvite={machine.onAcceptInvite}
            onDiscardInvite={machine.onDiscardInvite}
            onRotate={machine.onRotate}
            onMfaEnrolled={machine.onMfaEnrolled}
            onVerifyMfa={machine.onVerifyMfa}
            onSignOut={machine.onSignOut}
          />
        ) : null}

        {screen.stage === 'signedIn' ? (
          <WorkConsole
            who={screen.who}
            tab={tab}
            routeKey={hash}
            onSelectTab={onSelectTab}
            revision={revision}
            reconnecting={reconnect.reconnecting}
            failures={machine.failures}
            oidcBound={machine.oidcBound}
            onDismissOidcBound={machine.dismissOidcBound}
            onTenantChanged={machine.onTenantChanged}
            onSignOut={machine.onSignOut}
            navOpen={navOpen}
            onNavClose={closeNav}
          />
        ) : null}
      </Layout>
    </FailureReporterProvider>
  );
  return who === null ? (
    shell
  ) : (
    <PermissionProvider key={who.tenant} tenant={who.tenant}>
      {shell}
    </PermissionProvider>
  );
}
