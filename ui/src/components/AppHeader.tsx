import { MenuOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { Button, Grid, Layout, Segmented, Typography } from 'antd';
import { useTabVisibility } from '../hooks/useTabVisibility';
import { t, type Locale } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import type { ThemeMode } from '../theme';

/**
 * The shell's header, drawn for every stage of the session: the title and subtitle, the language switch and
 * the theme switch. It owns no state - the two preferences live in their own stores and arrive as props, which
 * is what keeps the header identical whether the gate or the work console is underneath it.
 *
 * <p>The faceplate is a plain sticky bar in both themes. The title sits beside the console's bolt on a small
 * accent mark, the subtitle is a quiet secondary line, and the bottom edge is a single hairline - no
 * decorative scale or glow. The one motif the work area repeats is the monospace screen code above each page
 * title, not anything in the header.
 *
 * <p>Narrow screens get the same header with two relaxations, not a second header: the subtitle drops away (the
 * title already says what the console is), and - when the work console passes `onOpenMenu`, meaning its own
 * sidebar is gone - the nav hamburger appears here. Both halves wrap onto the next line instead of clipping,
 * so the header may grow taller below 768px but nothing in it becomes unreachable.
 *
 * <p>The right half also carries the one entry that is not a screen of its own: the upgrade entry. It is a
 * single link to the screen, not a picker - that screen already has the platform and agent sections as tabs,
 * and offering the same choice twice (once here, once there) makes the operator wonder which one counts. It is
 * rendered only when the session may use one of the sections, so a signed-in operator with neither grant never
 * sees a door to a 403.
 */
export function AppHeader(props: {
  mode: ThemeMode;
  onToggleTheme: () => void;
  locale: Locale;
  onSetLocale: (next: Locale) => void;
  onOpenMenu?: () => void;
  onNavigate?: (route: string) => void;
}) {
  const narrow = Grid.useBreakpoint().md === false;
  const permissions = usePermissions();
  const canOpen = useTabVisibility(permissions);
  const mayUpgrade = canOpen('upgrades');
  // With no permission snapshot the console draws a gate, not a drawer: a hamburger that opens nothing is
  // worse than no hamburger, so the button only exists when there is navigation behind it.
  const mayOpenMenu = permissions.loaded && permissions.permissions !== null;
  return (
    <Layout.Header className="lp-header">
      <div className="lp-header-left">
        {props.onOpenMenu && narrow && mayOpenMenu ? (
          <Button
            type="text"
            className="lp-nav-toggle"
            icon={<MenuOutlined />}
            aria-label={t('app.openMenu')}
            onClick={props.onOpenMenu}
          />
        ) : null}
        <div className="lp-brand">
          {/* The bolt is decoration: the title beside it is the accessible name for this corner. */}
          <span className="lp-brand-mark" aria-hidden="true">
            <ThunderboltOutlined />
          </span>
          <div className="lp-brand-copy">
            {/* The title stays a level-1 heading - styled back down to the faceplate's size so the semantics
                change, not the look. */}
            <Typography.Title level={1} className="lp-brand-title">
              {t('app.title')}
            </Typography.Title>
            {narrow ? null : (
              <Typography.Text className="lp-brand-sub">{t('app.subtitle')}</Typography.Text>
            )}
          </div>
        </div>
      </div>
      <div className="lp-header-right">
        {/* The upgrade entry is the header's one functional entry, and a link rather than a picker: the
            screen it opens already carries the platform/agent tabs. */}
        {props.onNavigate !== undefined && mayUpgrade ? (
          <Button
            type="text"
            icon={<ThunderboltOutlined />}
            onClick={() => props.onNavigate?.('#/upgrades')}
          >
            {t('upgrade.menu')}
          </Button>
        ) : null}
        {/* Each language is named in its own language, not translated: an operator who cannot read the screen
            they are on must still be able to find their own. These two captions are therefore the only text
            in the console that does not come from the catalog. */}
        <Segmented
          aria-label={t('app.language')}
          value={props.locale}
          onChange={(value) => props.onSetLocale(value as Locale)}
          options={[
            { label: '中文', value: 'zh' },
            { label: 'English', value: 'en' },
          ]}
        />
        <Segmented
          aria-label={t('app.theme')}
          value={props.mode}
          onChange={() => props.onToggleTheme()}
          options={[
            { label: t('app.theme.light'), value: 'light' },
            { label: t('app.theme.dark'), value: 'dark' },
          ]}
        />
      </div>
    </Layout.Header>
  );
}
