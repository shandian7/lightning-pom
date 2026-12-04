import { type ThemeConfig, theme as antdTheme } from 'antd';
import { useCallback, useMemo, useSyncExternalStore } from 'react';
import { PALETTE } from './palette';
import { readStoredValue, writeStoredValue } from './utils/storage';

export type ThemeMode = 'light' | 'dark';

const STORAGE_KEY = 'lightningpom:v1:theme';
const LEGACY_STORAGE_KEY = 'lightningpom-theme';

/**
 * The console's typefaces, repeated from `styles.css` because antd derives its own type scale from the
 * token rather than from the stylesheet. No web font is fetched: a control plane is read on isolated networks,
 * and a missing font file would push every screen back to the browser's default. The reading face falls
 * through Avenir Next / Segoe UI Variable to the platform humanist UI font and then to PingFang/Microsoft
 * YaHei; the display face in the stylesheet adds SF Pro Display ahead of the same fallbacks.
 */
const FONT_BODY =
  '"SF Pro Text", "Avenir Next", "Segoe UI Variable", "Segoe UI", "PingFang SC", "HarmonyOS Sans SC", "Microsoft YaHei", sans-serif';
export const FONT_MONO =
  '"SF Mono", "Cascadia Code", "JetBrains Mono", "IBM Plex Mono", Menlo, Consolas, "Noto Sans Mono CJK SC", monospace';

/**
 * The remembered theme, resolved the same way the hook does, and exported so `main.tsx` can put the mode on
 * `<html>` before the first React render. Without that early attribute the stylesheet would paint one light
 * frame for an operator whose machine is dark.
 */
export function initialThemeMode(): ThemeMode {
  const stored = readStoredValue(STORAGE_KEY, LEGACY_STORAGE_KEY);
  if (stored === 'light' || stored === 'dark') {
    return stored;
  }
  return typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-color-scheme: dark)').matches
    ? 'dark'
    : 'light';
}

/**
 * WCAG 2.2 §2.5.8, target size: the controls an operator taps most - the pager's items and the small buttons
 * that ride with every card header - clear 24×24 in both themes. Text inputs keep compact's 12px density:
 * keeping a dense roster readable is §0's ruling, so they remain the audit's accepted exception.
 */
const TARGET_COMPONENTS = {
  Pagination: { itemSizeSM: 24 },
  Button: { controlHeightSM: 24 },
};

/**
 * WCAG AA overrides for the tokens dense screens lean on. Ant Design's stock seeds were tuned for 14px
 * text; under compact's 12px the primary mint, the status greens and the warning orange all fall below
 * the 4.5:1 floor for small text (2026-11-20 audit: 95 low-contrast nodes, all of them on default token
 * colors). Seeds move one step down their stock ramp - buttons keep white-on-color text at a passing
 * ratio - and the text map tokens are pinned explicitly, because a status tag reads ramp step 7 and must
 * not depend on where the ramp generator lands it for a new seed.
 */
const CONTRAST_TOKENS: Record<ThemeMode, ThemeConfig> = {
  light: {
    token: {
      fontFamily: FONT_BODY,
      fontFamilyCode: FONT_MONO,
      // Small corners for the flat panels, and a border that still reads as an edge for an input
      // (3:1 against the white container).
      borderRadius: 8,
      borderRadiusLG: 10,
      borderRadiusSM: 6,
      colorBgLayout: '#F7F7F8',
      colorBgContainer: '#ffffff',
      colorBgElevated: '#ffffff',
      colorBorder: '#8A8A92',
      colorBorderSecondary: '#E4E4E7',
      colorSplit: '#EFEFF1',
      colorPrimary: PALETTE.light.accent,
      colorLink: PALETTE.light.accent,
      colorInfo: PALETTE.light.accent,
      colorPrimaryText: PALETTE.light.accent,
      colorInfoText: '#044c37',
      colorSuccessText: PALETTE.light.success,
      colorWarningText: PALETTE.light.warning,
      colorError: PALETTE.light.error,
      colorErrorText: PALETTE.light.error,
      // The antd-level text steps point at the same ink ramp the console paints, so a component that
      // reads its colour from the theme (tooltips, breadcrumbs) matches one that reads the CSS variable.
      colorTextTertiary: 'var(--lp-ink-3)',
      colorTextQuaternary: 'var(--lp-ink-4)',
    },
    components: {
      Layout: {
        headerBg: 'transparent',
        headerColor: '#18181B',
        siderBg: 'transparent',
        lightSiderBg: 'transparent',
        bodyBg: 'transparent',
      },
      Menu: {
        // The selected background is painted by styles.css's --lp-nav-selected (a quiet accent tint); the
        // token stays transparent on purpose - that is "hand it to the CSS", not "no selection background".
        // The label takes the accent, not white, so it clears AA on the tint.
        itemBg: 'transparent',
        itemColor: '#52525B',
        itemHoverColor: '#18181B',
        itemHoverBg: 'transparent',
        itemSelectedColor: '#047857',
        itemSelectedBg: 'transparent',
        itemHeight: 42,
        itemBorderRadius: 6,
        itemMarginInline: 10,
        itemMarginBlock: 3,
        iconSize: 15,
      },
      Card: {
        headerBg: 'transparent',
        headerFontSize: 14,
        headerHeight: 44,
        headerPadding: 20,
        bodyPadding: 16,
      },
      Table: {
        // The header band is painted by styles.css's --lp-panel-2; the token stays transparent on purpose.
        // 12px normal text needs >=4.5:1: #71717A measures 4.32 on --lp-panel-2 (#f2f2f4) and 4.83 on
        // the white panel, so the header leads with a darker ink step rather than relying on bold alone.
        headerBg: 'transparent',
        headerColor: '#52525B',
        headerSplitColor: 'transparent',
        headerBorderRadius: 0,
        borderColor: '#E4E4E7',
        rowHoverBg: 'transparent',
      },
      // Compact drops the status tag to 10px; even a passing ratio has no margin that small. 12px is
      // the smallest tag text the audit accepted.
      Tag: {
        fontSizeSM: 12,
        // Tag text colours are pinned at the component level, on purpose. The status colours
        // (`colorSuccess`, `colorWarning`) cannot simply move down a ramp step at the seed: their
        // step-1 backgrounds (success and warning alerts, tag fills) are derived from the same seed,
        // and a darker seed drags those backgrounds into murky sage and beige. Scoped to Tag, the
        // status text darkens while every alert background stays on the stock pale steps. The same
        // mechanism covers the preset ramp steps (`green7`, `orange7`) that only the palette
        // regeneration writes - blue and red ship passing stock values and stay untouched.
        colorSuccess: PALETTE.light.success,
        colorWarning: PALETTE.light.warning,
        green7: PALETTE.light.success,
        orange7: PALETTE.light.warning,
        // The filled status variants read `colorInfo`/`colorError` plus their *Bg steps straight from the
        // seed, so a deep seed drags the tints to murky sage and beige; text and background are pinned
        // together (light ratios: 4.79 / 4.70 / 5.78 / 4.87 on the tints). The preset ramp misses two
        // tags the console uses - gold ("已密封") and volcano - whose stock step-7 text fails AA.
        colorInfo: PALETTE.light.accent,
        colorInfoBg: '#e6f2f0',
        colorSuccessBg: '#e3efe0',
        colorWarningBg: '#f5ecd9',
        colorErrorBg: '#fdeceb',
        gold7: '#874d00',
        volcano7: '#ad2102',
      },
      ...TARGET_COMPONENTS,
    },
  },
  dark: {
    token: {
      fontFamily: FONT_BODY,
      fontFamilyCode: FONT_MONO,
      borderRadius: 8,
      borderRadiusLG: 10,
      borderRadiusSM: 6,
      colorBgLayout: '#09090B',
      colorBgContainer: '#131316',
      colorBgElevated: '#1A1A1E',
      colorBorder: '#6B6B74',
      colorBorderSecondary: '#27272A',
      colorSplit: '#232326',
      // The dark primary is pinned to the same deep mint as light: white button text on it passes
      // (5.5:1), while the text-layer tokens take the lighter mint step for contrast against the panel.
      colorPrimary: '#047857',
      colorLink: '#34D399',
      colorInfo: '#047857',
      colorPrimaryText: '#34D399',
      colorInfoText: '#34D399',
      colorSuccessText: '#95de64',
      colorWarningText: '#ffc53d',
      colorErrorText: '#ff7875',
      colorTextTertiary: 'var(--lp-ink-3)',
      colorTextQuaternary: 'var(--lp-ink-4)',
    },
    components: {
      Layout: {
        headerBg: 'transparent',
        headerColor: '#FAFAFA',
        siderBg: 'transparent',
        lightSiderBg: 'transparent',
        bodyBg: 'transparent',
      },
      Menu: {
        // The selected background is painted by styles.css's --lp-nav-selected (maps to --lp-accent-soft in
        // dark); the token stays transparent on purpose. The label takes the light accent step for AA.
        itemBg: 'transparent',
        itemColor: '#A1A1AA',
        itemHoverColor: '#FAFAFA',
        itemHoverBg: 'transparent',
        itemSelectedColor: '#34D399',
        itemSelectedBg: 'transparent',
        itemHeight: 42,
        itemBorderRadius: 6,
        itemMarginInline: 10,
        itemMarginBlock: 3,
        iconSize: 15,
      },
      Card: {
        headerBg: 'transparent',
        headerFontSize: 14,
        headerHeight: 44,
        headerPadding: 20,
        bodyPadding: 16,
      },
      Table: {
        // The header band is painted by styles.css's --lp-panel-2; the token stays transparent on purpose.
        headerBg: 'transparent',
        headerColor: '#8B8B93',
        headerSplitColor: 'transparent',
        headerBorderRadius: 0,
        borderColor: '#27272A',
        rowHoverBg: 'transparent',
      },
      Tag: {
        fontSizeSM: 12,
        // Dark keeps the same device as light: status text on its own quiet tint, both pinned because the
        // dark algorithm re-derives the seed into #06694d (2.7:1 on the derived tint). Ratios: 8.88 /
        // 9.98 / 10.05 / 6.64.
        colorInfo: PALETTE.dark.accent,
        colorInfoBg: '#0e1f1a',
        colorSuccess: PALETTE.dark.success,
        colorSuccessBg: '#152413',
        colorWarning: PALETTE.dark.warning,
        colorWarningBg: '#2a2110',
        colorError: PALETTE.dark.error,
        colorErrorBg: '#2c1618',
      },
      // The algorithm also re-derives the *global* info/link steps to deep greens (#06694d / #2fb685),
      // which read as a second, muddier mint next to the stylesheet's #34d399. Scoping the accent to
      // the surfaces that draw it outside the Tag component closes that drift; buttons deliberately keep
      // their deep fill, whose white label is what passes AA.
      Alert: { colorInfo: PALETTE.dark.accent },
      Badge: { colorInfo: PALETTE.dark.accent },
      Progress: { defaultColor: PALETTE.dark.accent },
      Modal: { colorInfo: PALETTE.dark.accent },
      // Typography.Link draws colorLink / colorLinkHover / colorLinkActive; the algorithm's link step
      // (#2fb685, and its darker hover) was a third green next to the stylesheet's #34d399.
      Typography: {
        colorLink: PALETTE.dark.accent,
        colorLinkHover: PALETTE.dark.accent,
        colorLinkActive: PALETTE.dark.accent,
      },
      ...TARGET_COMPONENTS,
      Pagination: { ...TARGET_COMPONENTS.Pagination, itemActiveColor: PALETTE.dark.accent },
    },
  },
};

export function themeTokens(mode: ThemeMode): ThemeConfig {
  return CONTRAST_TOKENS[mode];
}

let currentMode: ThemeMode = initialThemeMode();
const listeners = new Set<() => void>();

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function setMode(next: ThemeMode): void {
  if (next === currentMode) {
    return;
  }
  currentMode = next;
  writeStoredValue(STORAGE_KEY, next);
  // The stylesheet's painted surfaces (page grid, header, paper rail) are CSS variables keyed on this
  // attribute, so the React preference and the document's colour scheme cannot drift apart.
  document.documentElement.dataset.theme = next;
  listeners.forEach((listener) => {
    listener();
  });
}

/**
 * The console starts in the mode the machine is in and remembers the operator's choice: an operations screen
 * stays open for hours, so "follow the system until told otherwise" is the only default that does not require
 * a click before first reading. One module store keeps the shell and every chart on the same mode.
 *
 * Compact is not a preference here. The screens are dense - machine lists, running commands, audit rows -
 * and Ant Design's compact algorithm is what keeps a page of them inside one viewport.
 */
export function useUiTheme() {
  const mode = useSyncExternalStore(
    subscribe,
    () => currentMode,
    () => currentMode,
  );

  const algorithm = useMemo(
    () =>
      mode === 'dark'
        ? [antdTheme.darkAlgorithm, antdTheme.compactAlgorithm]
        : [antdTheme.defaultAlgorithm, antdTheme.compactAlgorithm],
    [mode],
  );

  const toggle = useCallback(() => {
    setMode(currentMode === 'dark' ? 'light' : 'dark');
  }, []);

  return { mode, algorithm, toggle };
}
