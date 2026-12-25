// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { MenuOutlined, SettingOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { Button, Drawer, Grid, Layout, Segmented, Typography } from 'antd';
import { type ReactNode, useEffect, useState } from 'react';
import { t, type Locale } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import type { TextScale, ThemeMode } from '../theme';

/**
 * One preference control. Inline in the wide header it is the bare Segmented; inside the narrow preferences
 * drawer it gains a visible caption so the three stacked choices read as labelled groups rather than three
 * unlabelled rows.
 */
function PreferenceField(props: { label: string; stacked: boolean; children: ReactNode }) {
  if (!props.stacked) {
    return <>{props.children}</>;
  }
  return (
    <div className="lp-prefs-group">
      <span className="lp-prefs-label">{props.label}</span>
      {props.children}
    </div>
  );
}

/**
 * The three preferences - language, appearance and text size - as one unit, so the wide header and the
 * narrow drawer cannot drift apart. The text-size steps are the supported path to 200% enlargement (see
 * theme.ts); each surface keeps the same values and the same handlers.
 */
function PreferenceSegments(props: {
  stacked: boolean;
  mode: ThemeMode;
  onToggleTheme: () => void;
  locale: Locale;
  onSetLocale: (next: Locale) => void;
  textScale: TextScale;
  onSetTextScale: (next: TextScale) => void;
}) {
  return (
    <>
      <PreferenceField label={t('app.language')} stacked={props.stacked}>
        {/* Each language is named in its own language, not translated: an operator who cannot read the screen
            they are on must still be able to find their own. These two captions are therefore the only text
            in the console that does not come from the catalog. */}
        <Segmented
          block={props.stacked}
          aria-label={t('app.language')}
          value={props.locale}
          onChange={(value) => props.onSetLocale(value as Locale)}
          options={[
            { label: '中文', value: 'zh' },
            { label: 'English', value: 'en' },
          ]}
        />
      </PreferenceField>
      <PreferenceField label={t('app.theme')} stacked={props.stacked}>
        <Segmented
          block={props.stacked}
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
      </PreferenceField>
      <PreferenceField label={t('app.textSize')} stacked={props.stacked}>
        {/* The options are the four whole multiples the root zoom accepts; a click on the current one is a
            no-op in the store. */}
        <Segmented
          block={props.stacked}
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
      </PreferenceField>
    </>
  );
}

/**
 * The live viewport width. `Grid.useBreakpoint` only re-renders when a raw media-query boundary (576/768/
 * 992/1200) is crossed, but the effective breakpoint moves with the text scale: at 150% the header leaves
 * its compact form at a 1152px window, which is not one of those boundaries. A resize listener keeps the
 * fit tier in step while the operator drags a desktop window instead of waiting for the next boundary.
 */
function useViewportWidth(): number {
  const [width, setWidth] = useState(() =>
    typeof window === 'undefined' ? 1280 : window.innerWidth,
  );
  useEffect(() => {
    const onResize = () => setWidth(window.innerWidth);
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  }, []);
  return width;
}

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
  const [prefsOpen, setPrefsOpen] = useState(false);
  // Media queries do not follow the root `zoom` the text-size control applies: at 200% on a 390px phone the
  // layout is 195 CSS px wide while `matchMedia` still reports 390, and at 200% on a 1280 desktop the three
  // inline groups wrapped to a 212px-tall header. The fit tier therefore reads the width the controls
  // actually have (viewport / scale), and the three inline groups give way to the drawer whenever that
  // width falls below the sidebar breakpoint.
  const effectiveWidth = useViewportWidth() / props.textScale;
  const compactPrefs = narrow || effectiveWidth < 768;
  const fit =
    effectiveWidth < 245
      ? 'minimal'
      : effectiveWidth < 305
        ? 'icon'
        : effectiveWidth < 345
          ? 'narrow'
          : 'full';
  const headerClass = `lp-header${compactPrefs ? ` lp-header--compact lp-header--fit-${fit}` : ''}`;
  // Widening past the breakpoint (or lowering the text size) brings the inline groups back; a remembered
  // open flag would otherwise leave the drawer unopened but still armed the next time the layout narrows.
  useEffect(() => {
    if (!compactPrefs) {
      setPrefsOpen(false);
    }
  }, [compactPrefs]);
  const prefs = {
    mode: props.mode,
    onToggleTheme: props.onToggleTheme,
    locale: props.locale,
    onSetLocale: props.onSetLocale,
    textScale: props.textScale,
    onSetTextScale: props.onSetTextScale,
  };
  return (
    <>
      <Layout.Header className={headerClass}>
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
          {compactPrefs ? (
            // When the effective width cannot carry the three inline groups they stack into rows as tall as
            // the viewport itself (55% at 200% on a phone). One button opens the same controls in a drawer,
            // so the faceplate stays one compact row at every text size.
            <Button
              type="text"
              className="lp-prefs-toggle"
              icon={<SettingOutlined />}
              aria-label={t('app.preferences')}
              aria-haspopup="dialog"
              aria-expanded={prefsOpen}
              onClick={() => setPrefsOpen(true)}
            >
              <span className="lp-prefs-toggle-label">{t('app.preferences')}</span>
            </Button>
          ) : (
            <PreferenceSegments {...prefs} stacked={false} />
          )}
        </div>
      </Layout.Header>
      {compactPrefs ? (
        <Drawer
          className="lp-prefs-drawer"
          open={prefsOpen}
          onClose={() => setPrefsOpen(false)}
          placement="right"
          // The CSS viewport is not scaled by root zoom, so a fixed 320px drawer becomes 640 device px at
          // 200% and hangs off the left edge. Size it from the same effective width the fit tiers use.
          size={Math.min(320, effectiveWidth)}
          title={t('app.preferences')}
        >
          <div className="lp-prefs-body">
            <PreferenceSegments {...prefs} stacked />
          </div>
        </Drawer>
      ) : null}
    </>
  );
}
