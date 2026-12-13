import { MenuOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { Button, Grid, Layout, Segmented, Typography } from 'antd';
import { t, type Locale } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import type { TextScale, ThemeMode } from '../theme';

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
 * <p>The right half is deliberately only preferences: every screen, upgrades included, is reached through
 * the console's navigation, so the header never competes with the menu for the same destination. The three
 * preferences are appearance, language and text size. The appearance switch is a deliberate, documented
 * deviation from the HIG's "avoid an app-specific appearance setting": this is a browser app with no system
 * theme API to bind to, and the mode still starts from `prefers-color-scheme`, so the switch is an override
 * of the system choice rather than a second independent source of truth.
 */
export function AppHeader(props: {
  mode: ThemeMode;
  onToggleTheme: () => void;
  locale: Locale;
  onSetLocale: (next: Locale) => void;
  textScale: TextScale;
  onSetTextScale: (next: TextScale) => void;
  onOpenMenu?: () => void;
}) {
  const narrow = Grid.useBreakpoint().md === false;
  const permissions = usePermissions();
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
          // A single-choice group whose selection *is* the state: clicking the mode already on must not
          // invert it. The value is read, so the toggle fires only on an actual change of choice.
          onChange={(value) => {
            if (value !== props.mode) {
              props.onToggleTheme();
            }
          }}
          options={[
            { label: t('app.theme.light'), value: 'light' },
            { label: t('app.theme.dark'), value: 'dark' },
          ]}
        />
        {/* Text size is a supported path to 200% enlargement, not a browser-setting treasure hunt. The
            options are the four whole multiples the root zoom accepts; a click on the current one is a
            no-op in the store. */}
        <Segmented
          aria-label={t('app.textSize')}
          value={props.textScale}
          onChange={(value) => props.onSetTextScale(value as TextScale)}
          options={[
            { label: t('app.textSize.100'), value: 1 },
            { label: t('app.textSize.125'), value: 1.25 },
            { label: t('app.textSize.150'), value: 1.5 },
            { label: t('app.textSize.200'), value: 2 },
          ]}
        />
      </div>
    </Layout.Header>
  );
}
