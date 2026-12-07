import { Flex, Result, Spin } from 'antd';
import { lazy, memo, Suspense, type ComponentType } from 'react';
import type { Principal } from '../api/api';
import { ErrorBoundary } from '../components/ErrorBoundary';
import type { Reporter } from '../components/FailureAlert';
import { useTabVisibility } from '../hooks/useTabVisibility';
import { t } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import type { Tab } from '../tabs';
import { MfaCard } from './me/MfaCard';
import { OidcBindCard } from './me/OidcBindCard';
import { WhoCard } from './me/WhoCard';

// M1 (2026-11-12): the screens are code-split. The terminal's xterm dependency used to sit in the main
// bundle because Assets imported it statically; with this split it travels in the assets chunk instead.
const HomeScreen = lazy(() => import('./Home').then((module) => ({ default: module.HomeScreen })));
const AiScreen = lazy(() =>
  import('./ai/AiScreen').then((module) => ({ default: module.AiScreen })),
);
const McpScreen = lazy(() => import('./Mcp').then((module) => ({ default: module.McpScreen })));
const KbScreen = lazy(() => import('./Kb').then((module) => ({ default: module.KbScreen })));
const AgentsScreen = lazy(() =>
  import('./Agents').then((module) => ({ default: module.AgentsScreen })),
);
const AssetsScreen = lazy(() =>
  import('./Assets').then((module) => ({ default: module.AssetsScreen })),
);
const AuditScreen = lazy(() =>
  import('./Audit').then((module) => ({ default: module.AuditScreen })),
);
const OrganizationScreen = lazy(() =>
  import('./Organization').then((module) => ({ default: module.OrganizationScreen })),
);
const ScriptsScreen = lazy(() =>
  import('./Scripts').then((module) => ({ default: module.ScriptsScreen })),
);
const BuildsScreen = lazy(() =>
  import('./Builds').then((module) => ({ default: module.BuildsScreen })),
);
const PipelinesScreen = lazy(() =>
  import('./Pipelines').then((module) => ({ default: module.PipelinesScreen })),
);
const RegistriesScreen = lazy(() =>
  import('./Registries').then((module) => ({ default: module.RegistriesScreen })),
);
const SystemScreen = lazy(() =>
  import('./System').then((module) => ({ default: module.SystemScreen })),
);
const UpgradesScreen = lazy(() =>
  import('./Upgrades').then((module) => ({ default: module.UpgradesScreen })),
);
const AlertsScreen = lazy(() =>
  import('./Alerts').then((module) => ({ default: module.AlertsScreen })),
);

/** The props the outlet hands every screen; each screen reads the ones it cares about. */
type OutletProps = {
  who: Principal;
  report: Reporter;
  onTenantChanged: () => Promise<void>;
  onSignOut: () => Promise<void>;
};

/** The "my account" branch is the only one that is not a lazily loaded module - it is two small cards that are already part of the shell. */
const MeScreen = ({ who, report, onSignOut }: OutletProps) => (
  <>
    <WhoCard who={who} onSignOut={() => void onSignOut()} />
    <MfaCard report={report} />
    <OidcBindCard report={report} />
  </>
);

/**
 * One screen per tab, read off the map: adding a screen is one lazy entry and one map line, not another
 * rung on a ternary chain. Every route is loaded lazily, mounted under a boundary keyed by the tab, and
 * handed the one alert slot the shell owns.
 */
const SCREENS: Record<Tab, ComponentType<OutletProps>> = {
  home: ({ report }) => <HomeScreen report={report} />,
  ai: ({ report }) => <AiScreen report={report} />,
  mcp: ({ report }) => <McpScreen report={report} />,
  kb: ({ report }) => <KbScreen report={report} />,
  agents: ({ report }) => <AgentsScreen report={report} />,
  assets: ({ report }) => <AssetsScreen report={report} />,
  scripts: ({ report }) => <ScriptsScreen report={report} />,
  builds: ({ report }) => <BuildsScreen report={report} />,
  pipelines: ({ report }) => <PipelinesScreen report={report} />,
  registries: ({ report }) => <RegistriesScreen report={report} />,
  alerts: ({ report }) => <AlertsScreen report={report} />,
  audit: ({ report }) => <AuditScreen report={report} />,
  system: ({ report }) => <SystemScreen report={report} />,
  upgrades: ({ report }) => <UpgradesScreen report={report} />,
  org: ({ report }) => <OrganizationScreen report={report} />,
  me: MeScreen,
};

type ScreenOutletProps = {
  tab: Tab;
  who: Principal;
  report: Reporter;
  onTenantChanged: () => Promise<void>;
  onSignOut: () => Promise<void>;
};

export const ScreenOutlet = memo(function ScreenOutlet(props: ScreenOutletProps) {
  const permissions = usePermissions();
  const canOpen = useTabVisibility(permissions);
  if (!canOpen(props.tab)) {
    return <Result status="403" title={t('permission.denied')} />;
  }
  const Screen = SCREENS[props.tab];
  return (
    <Suspense
      fallback={
        // The fallback reserves the page's height: a bare spinner collapsed the layout, and the arriving
        // screen then pushed everything below it into a new place.
        <div className="lp-screen-loading">
          <Spin description={t('app.loadingScreen')} />
        </div>
      }
    >
      <ErrorBoundary key={props.tab}>
        {/* The shell owns the screens' vertical rhythm: one Flex here is why the screens themselves no
            longer carry a full-width Space wrapper of their own. */}
        <Flex vertical gap={16} className="lp-screen">
          {/* The tenant key matches the PermissionProvider's own: a tenant switch already remounts the
              console, so this only pins the same identity one level lower. */}
          <Screen
            key={props.who.tenant}
            who={props.who}
            report={props.report}
            onTenantChanged={props.onTenantChanged}
            onSignOut={props.onSignOut}
          />
        </Flex>
      </ErrorBoundary>
    </Suspense>
  );
});
