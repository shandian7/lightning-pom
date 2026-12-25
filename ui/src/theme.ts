// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { type ThemeConfig, theme as antdTheme } from 'antd';
import { useCallback, useMemo, useSyncExternalStore } from 'react';
import { INCREASED_CONTRAST, PALETTE } from './palette';
import { readStoredValue, writeStoredValue } from './utils/storage';

export type ThemeMode = 'light' | 'dark';

/**
 * Text size, as a multiple of the browser's own default. The console is read on wall-mounted displays and
 * by operators who need larger type; a four-step control gives a supported path to the 200% enlargement
 * HIG asks for, without requiring an operator to find the browser's font setting.
 *
 * The scale is applied as `zoom` on the document root, not by rewriting the type scale to rem. Two reasons:
 * Ant Design's `compactAlgorithm` does arithmetic on numeric fontSize tokens, so a rem string produces NaN;
 * and ECharts draws its labels on a canvas, where rem has no meaning. Root zoom reaches all three layers -
 * the stylesheet's px rungs, AntD's numeric tokens and the chart canvas - with one value, and the 200% E2E
 * already proves the layout survives it.
 */
export type TextScale = 1 | 1.25 | 1.5 | 2;
const TEXT_SCALES: readonly TextScale[] = [1, 1.25, 1.5, 2];
const TEXT_SCALE_KEY = 'lightningpom:v1:text-scale';
/** The browser default root size that the 12/13/14/15/20 px rungs were designed against. */
const DESIGN_ROOT_PX = 16;

const STORAGE_KEY = 'lightningpom:v1:theme';
const LEGACY_STORAGE_KEY = 'lightningpom-theme';
const CONTRAST_QUERY = '(prefers-contrast: more)';

function readStoredTextScale(): TextScale {
  const stored = readStoredValue(TEXT_SCALE_KEY);
  const value = stored === null ? NaN : Number(stored);
  return TEXT_SCALES.includes(value as TextScale) ? (value as TextScale) : 1;
}

/**
 * The browser's own default text size, captured before we apply any zoom of ours. An operator who enlarges
 * the browser font therefore gets a larger console without touching the in-app control, and the in-app
 * control multiplies that preference instead of replacing it. Cached because a later read would observe
 * our own zoom.
 */
function browserTextRatio(): number {
  if (typeof window === 'undefined' || typeof window.getComputedStyle !== 'function') {
    return 1;
  }
  try {
    const px = parseFloat(window.getComputedStyle(document.documentElement).fontSize);
    return Number.isFinite(px) && px > 0 ? px / DESIGN_ROOT_PX : 1;
  } catch {
    return 1;
  }
}

const systemTextRatio = browserTextRatio();
let currentTextScale = readStoredTextScale();

/**
 * The console's typefaces, repeated from `styles.css` because antd derives its own type scale from the
 * token rather than from the stylesheet. No web font is fetched: a control plane is read on isolated networks,
 * and a missing font file would push every screen back to the browser's default.
 */
const FONT_BODY =
  '"SF Pro Text", "Avenir Next", "Segoe UI Variable", "Segoe UI", "PingFang SC", "HarmonyOS Sans SC", "Microsoft YaHei", sans-serif';
export const FONT_MONO =
  '"SF Mono", "Cascadia Code", "JetBrains Mono", "IBM Plex Mono", Menlo, Consolas, "Noto Sans Mono CJK SC", monospace';

/**
 * The typographic single source of truth for every AntD component - including ones that render into
 * portals (Modal, Drawer, Dropdown, Tooltip), which no page-scoped CSS selector can reach. The scale
 * is five steps: 12 (small: table heads, tags, labels) / 13 (body) / 14 (card titles, section heads) /
 * 15 (large: modal & drawer titles) / 20 (page & detail titles, via styles.css). `compactAlgorithm`
 * keeps the tight control heights but must not shrink these sizes; it is paired with the explicit
 * base sizes below so nothing drifts.
 *
 * Emphasis weight is pinned at 600 everywhere (no 500): Microsoft YaHei ships only 400/700, so a 500
 * renders as thin 400 while Segoe UI shows a real 500 - and 600 maps to a true bold on both platforms.
 */
export const TYPOGRAPHY_BASE_TOKEN = {
  fontFamily: FONT_BODY,
  fontFamilyCode: FONT_MONO,
  fontSize: 13,
  fontSizeSM: 12,
  fontSizeLG: 15,
  fontWeightStrong: 600,
  fontSizeHeading1: 24,
  fontSizeHeading2: 20,
  fontSizeHeading3: 15,
  fontSizeHeading4: 14,
  fontSizeHeading5: 13,
} as const satisfies NonNullable<ThemeConfig['token']>;

/**
 * Per-component typography tokens, merged over the colour tokens in {@link buildAntdTheme}. Kept flat
 * per component on purpose: each entry only carries size/spacing tokens, never colour - colour stays
 * in the per-mode palette below, so the two concerns cannot drift apart.
 */
export const TYPOGRAPHY_COMPONENTS = {
  Menu: {
    itemHeight: 36,
    itemBorderRadius: 6,
    iconSize: 15,
    itemMarginInline: 10,
    itemPaddingInline: 10,
    fontSize: 13,
  },
  Card: { headerFontSize: 14, headerFontSizeSM: 13 },
  Modal: { titleFontSize: 15 },
  Drawer: { fontSizeLG: 15 },
  Form: { labelFontSize: 13 },
  Table: { fontSize: 13, cellFontSize: 13, cellFontSizeMD: 13, cellFontSizeSM: 12 },
  Tabs: { titleFontSize: 14, titleFontSizeSM: 13, titleFontSizeLG: 15 },
  Tag: { fontSizeSM: 12 },
  Select: { fontSize: 13, fontSizeSM: 12, fontSizeLG: 15 },
  Input: { fontSize: 13, fontSizeSM: 12, fontSizeLG: 15 },
  Button: { fontSize: 13, fontSizeSM: 12, fontSizeLG: 15 },
  Tooltip: { fontSize: 12 },
  Typography: {
    fontSizeHeading1: 24,
    fontSizeHeading2: 20,
    fontSizeHeading3: 15,
    fontSizeHeading4: 14,
    fontSizeHeading5: 13,
    titleMarginTop: 0,
  },
  // A KPI caption is a secondary label, not 13px body copy: without this pin the card titles inherit the
  // restored body rung and compete with the number they label.
  Statistic: { titleFontSize: 12 },
} as const satisfies Partial<NonNullable<ThemeConfig['components']>>;

/**
 * WCAG 2.2 §2.5.8, target size: the controls an operator taps most - the pager's items and the small buttons
 * that ride with every card header - clear 24×24 in both themes.
 */
const TARGET_COMPONENTS = {
  Pagination: { itemSizeSM: 24 },
  // The primary button's label is pinned white: antd would otherwise derive it from a bright seed,
  // and white-on-mint fails AA. The fill stays the deep green (token.colorPrimary), so the pair
  // clears AA in both modes - asserted in theme.test.
  Button: { controlHeightSM: 24, primaryColor: '#ffffff' },
};

type ComponentTokenMap = Record<string, Record<string, unknown>>;

/** One-level-deep merge: component names stay whole, keys inside a component combine. */
function mergeComponentTokens(
  base: ComponentTokenMap,
  override: ComponentTokenMap,
  extra: ComponentTokenMap = {},
): ComponentTokenMap {
  const merged: ComponentTokenMap = {};
  for (const name of Object.keys(base)) {
    merged[name] = { ...(base[name] as Record<string, unknown>) };
  }
  for (const source of [override, extra]) {
    for (const [name, tokens] of Object.entries(source)) {
      merged[name] = { ...(merged[name] ?? {}), ...(tokens as Record<string, unknown>) };
    }
  }
  return merged;
}

/**
 * WCAG AA overrides for the tokens dense screens lean on, plus per-mode component colours. Ant Design's
 * stock seeds were tuned for 14px text; under compact's 12px the primary mint, the status greens and the
 * warning orange all fall below the 4.5:1 floor for small text (2026-11-20 audit: 95 low-contrast nodes).
 * Seeds move one step down their stock ramp - buttons keep white-on-color text at a passing ratio - and the
 * text map tokens are pinned explicitly, because a status tag reads ramp step 7 and must not depend on
 * where the ramp generator lands it for a new seed.
 */
const COLOR_TOKENS: Record<
  ThemeMode,
  { token: NonNullable<ThemeConfig['token']>; components: ComponentTokenMap }
> = {
  light: {
    token: {
      // Small corners for the flat panels, and a border that still reads as an edge for an input
      // (3:1 against the white container).
      borderRadius: 8,
      borderRadiusLG: 10,
      borderRadiusSM: 6,
      colorBgLayout: PALETTE.light.surface.bg,
      colorBgContainer: PALETTE.light.surface.panel,
      colorBgElevated: PALETTE.light.surface.panel,
      colorBorder: PALETTE.light.line.strong,
      colorBorderSecondary: PALETTE.light.line.base,
      colorSplit: PALETTE.light.line.subtle,
      colorPrimary: PALETTE.light.accent,
      colorLink: PALETTE.light.accent,
      colorInfo: PALETTE.light.accent,
      colorPrimaryText: PALETTE.light.accent,
      colorInfoText: PALETTE.light.infoInk,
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
        headerColor: PALETTE.light.ink.base,
        siderBg: 'transparent',
        lightSiderBg: 'transparent',
        bodyBg: 'transparent',
      },
      Menu: {
        // The selected background is painted by styles.css's --lp-nav-selected (a quiet accent tint); the
        // token stays transparent on purpose - that is "hand it to the CSS", not "no selection background".
        // The label takes the accent, not white, so it clears AA on the tint.
        itemBg: 'transparent',
        itemColor: PALETTE.light.ink.secondary,
        itemHoverColor: PALETTE.light.ink.base,
        itemHoverBg: 'transparent',
        itemSelectedColor: PALETTE.light.accent,
        itemSelectedBg: 'transparent',
        // The section heads are labels, not destinations: smaller and fainter than the items under
        // them (still AA on the panel).
        groupTitleColor: 'var(--lp-ink-3)',
      },
      Card: {
        headerBg: 'transparent',
        headerHeight: 44,
        headerPadding: 20,
        bodyPadding: 16,
      },
      Table: {
        // The header band is painted by styles.css's --lp-panel-2; the token stays transparent on purpose.
        // 12px normal text needs >=4.5:1: the lighter ink steps fall below that on --lp-panel-2
        // (#f2f2f4), so the header leads with the secondary step rather than relying on bold alone.
        headerBg: 'transparent',
        headerColor: PALETTE.light.ink.secondary,
        headerSplitColor: 'transparent',
        headerBorderRadius: 0,
        borderColor: PALETTE.light.line.base,
        rowHoverBg: 'transparent',
      },
      // Compact drops the status tag to 10px; even a passing ratio has no margin that small. 12px is
      // the smallest tag text the audit accepted.
      Tag: {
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
        // together from the shared PALETTE (which also feeds the stylesheet's --lp-*-soft variables). The
        // preset ramp misses two tags the console uses - gold ("已密封") and volcano - whose stock step-7
        // text fails AA; both modes pin them here.
        colorInfo: PALETTE.light.accent,
        colorInfoBg: PALETTE.light.soft.info,
        colorSuccessBg: PALETTE.light.soft.success,
        colorWarningBg: PALETTE.light.soft.warning,
        colorErrorBg: PALETTE.light.soft.error,
        gold7: PALETTE.light.gold,
        volcano7: PALETTE.light.volcano,
      },
      ...TARGET_COMPONENTS,
    },
  },
  dark: {
    token: {
      borderRadius: 8,
      borderRadiusLG: 10,
      borderRadiusSM: 6,
      colorBgLayout: PALETTE.dark.surface.bg,
      colorBgContainer: PALETTE.dark.surface.panel,
      colorBgElevated: PALETTE.dark.surface.panel,
      colorBorder: PALETTE.dark.line.strong,
      colorBorderSecondary: PALETTE.dark.line.base,
      colorSplit: PALETTE.dark.line.subtle,
      // The dark primary is pinned to the deep green in both themes: white button text on it passes
      // (5.5:1), while the text-layer tokens take the lighter mint step for contrast against the panel.
      colorPrimary: PALETTE.dark.accentStrong,
      colorLink: PALETTE.dark.accent,
      colorInfo: PALETTE.dark.accentStrong,
      colorPrimaryText: PALETTE.dark.accent,
      colorInfoText: PALETTE.dark.infoInk,
      colorSuccessText: PALETTE.dark.success,
      colorWarningText: PALETTE.dark.warning,
      colorErrorText: PALETTE.dark.error,
      colorTextTertiary: 'var(--lp-ink-3)',
      colorTextQuaternary: 'var(--lp-ink-4)',
    },
    components: {
      Layout: {
        headerBg: 'transparent',
        headerColor: PALETTE.dark.ink.base,
        siderBg: 'transparent',
        lightSiderBg: 'transparent',
        bodyBg: 'transparent',
      },
      Menu: {
        // The selected background is painted by styles.css's --lp-nav-selected (maps to --lp-accent-soft in
        // dark); the token stays transparent on purpose. The label takes the light accent step for AA.
        itemBg: 'transparent',
        itemColor: PALETTE.dark.ink.secondary,
        itemHoverColor: PALETTE.dark.ink.base,
        itemHoverBg: 'transparent',
        itemSelectedColor: PALETTE.dark.accent,
        itemSelectedBg: 'transparent',
        groupTitleColor: 'var(--lp-ink-3)',
      },
      Card: {
        headerBg: 'transparent',
        headerHeight: 44,
        headerPadding: 20,
        bodyPadding: 16,
      },
      Table: {
        // The header band is painted by styles.css's --lp-panel-2; the token stays transparent on purpose.
        headerBg: 'transparent',
        headerColor: PALETTE.dark.ink.tertiary,
        headerSplitColor: 'transparent',
        headerBorderRadius: 0,
        borderColor: PALETTE.dark.line.base,
        rowHoverBg: 'transparent',
      },
      Tag: {
        // Dark keeps the same device as light: status text on its own quiet tint, both pinned from
        // PALETTE because the dark algorithm would derive a muddier pair. Ratios: 8.88 / 9.98 / 10.05 /
        // 6.64.
        colorInfo: PALETTE.dark.accent,
        colorInfoBg: PALETTE.dark.soft.info,
        colorSuccess: PALETTE.dark.success,
        colorSuccessBg: PALETTE.dark.soft.success,
        colorWarning: PALETTE.dark.warning,
        colorWarningBg: PALETTE.dark.soft.warning,
        colorError: PALETTE.dark.error,
        colorErrorBg: PALETTE.dark.soft.error,
        // The preset steps map per mode too: gold reads as warning, volcano as error - both pass AA
        // on their tints.
        gold7: PALETTE.dark.gold,
        volcano7: PALETTE.dark.volcano,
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

/**
 * Override the colour tokens that carry text and edges when Increase Contrast is on. Only colour is
 * touched: the compact type scale and the 4px spacing grid stay put, so a higher-contrast operator keeps
 * the same density and only gains separation. Every value comes from `INCREASED_CONTRAST`, which the
 * stylesheet also uses for its `--lp-*` variables - one source, two renderers.
 */
function highContrastTokens(mode: ThemeMode): {
  token: NonNullable<ThemeConfig['token']>;
  components: ComponentTokenMap;
} {
  const raised = INCREASED_CONTRAST[mode];
  return {
    token: {
      colorText: raised.ink.base,
      colorTextSecondary: raised.ink.secondary,
      colorTextTertiary: raised.ink.tertiary,
      colorTextQuaternary: raised.ink.quaternary,
      colorBorder: raised.line.strong,
      colorBorderSecondary: raised.line.base,
      colorSplit: raised.line.base,
      colorPrimary: raised.accent,
      colorLink: raised.accent,
      colorInfo: raised.accent,
      colorPrimaryText: raised.accent,
      colorInfoText: raised.accent,
      colorSuccessText: raised.success,
      colorWarningText: raised.warning,
      colorError: raised.error,
      colorErrorText: raised.error,
    },
    components: {
      Menu: {
        itemColor: raised.ink.secondary,
        itemHoverColor: raised.ink.base,
        itemSelectedColor: raised.accent,
        groupTitleColor: raised.ink.tertiary,
      },
      Table: { headerColor: raised.ink.secondary, borderColor: raised.line.base },
      Tag: {
        colorSuccess: raised.success,
        colorWarning: raised.warning,
        colorError: raised.error,
        colorInfo: raised.accent,
        green7: raised.success,
        orange7: raised.warning,
        gold7: raised.warning,
        volcano7: raised.error,
      },
    },
  };
}

/**
 * Assembles the full theme for a mode: compact spacing algorithm + the shared typographic tokens +
 * this mode's palette. Callers get the whole `ThemeConfig`; nothing here is mode-independent except
 * the typography and the typefaces.
 */
/**
 * Compact spacing with the typographic floor kept intact.
 *
 * `compactAlgorithm` derives the whole font map a second time, starting from the SM rung it received.
 * `fontSize` is a seed key, so formatToken drops it from the override bag and the final merge cannot put
 * it back: with the default seed the chain landed on a 10px base while `fontSizeSM` stayed at 12px - the
 * base rung was smaller than the small rung, and every component that inherits `token.fontSize`
 * (Segmented labels, Statistic titles, Typography secondary copy, Descriptions content, Pagination,
 * Alert) rendered 10px. The wrapper restores the 13px body rung the sheet and TYPOGRAPHY_BASE_TOKEN declare
 * after compact has had its say; component tokens pinned above still win for their own surfaces.
 */
const compactTypography: typeof antdTheme.compactAlgorithm = (seed, map) => ({
  ...antdTheme.compactAlgorithm(seed, map),
  fontSize: TYPOGRAPHY_BASE_TOKEN.fontSize,
});

export function buildAntdTheme(
  mode: ThemeMode,
  colorTokens: typeof COLOR_TOKENS,
  highContrast = false,
): ThemeConfig {
  const algorithms =
    mode === 'dark'
      ? [antdTheme.darkAlgorithm, compactTypography]
      : [antdTheme.defaultAlgorithm, compactTypography];
  const raised = highContrast ? highContrastTokens(mode) : null;

  return {
    algorithm: algorithms,
    token: {
      ...TYPOGRAPHY_BASE_TOKEN,
      ...colorTokens[mode].token,
      ...(raised?.token ?? {}),
    },
    components: mergeComponentTokens(
      TYPOGRAPHY_COMPONENTS as ComponentTokenMap,
      colorTokens[mode].components,
      (raised?.components ?? {}) as ComponentTokenMap,
    ) as NonNullable<ThemeConfig['components']>,
  };
}

export function themeTokens(mode: ThemeMode, highContrast = false): ThemeConfig {
  return buildAntdTheme(mode, COLOR_TOKENS, highContrast);
}

function systemIncreaseContrast(): boolean {
  return (
    typeof window !== 'undefined' &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia(CONTRAST_QUERY).matches
  );
}

let currentHighContrast = systemIncreaseContrast();

/** Publish the scale before the first render so the root is already zoomed when the shell paints. */
export function initialTextScaleValue(): TextScale {
  return currentTextScale;
}

/** Set the CSS-side contrast marker before React paints, so variables and tokens agree on frame one. */
export function applyInitialContrast(): void {
  if (typeof document === 'undefined') {
    return;
  }
  document.documentElement.dataset.contrast = currentHighContrast ? 'more' : 'normal';
}

/** Apply the remembered text scale to the document root. Safe to call more than once. */
export function applyTextScale(): void {
  if (typeof document === 'undefined') {
    return;
  }
  document.documentElement.style.zoom = String(systemTextRatio * currentTextScale);
}

function setTextScale(next: TextScale): void {
  if (next === currentTextScale) {
    return;
  }
  currentTextScale = next;
  writeStoredValue(TEXT_SCALE_KEY, String(next));
  applyTextScale();
  listeners.forEach((listener) => {
    listener();
  });
}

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
 * and Ant Design's compact algorithm is what keeps a page of them inside one viewport; the typographic
 * tokens above keep its density from shrinking any text.
 */
export function useUiTheme() {
  const mode = useSyncExternalStore(
    subscribe,
    () => currentMode,
    () => currentMode,
  );
  const textScale = useSyncExternalStore(
    subscribe,
    () => currentTextScale,
    () => currentTextScale,
  );
  const highContrast = useSyncExternalStore(
    subscribe,
    () => currentHighContrast,
    () => currentHighContrast,
  );

  const config = useMemo(
    () => buildAntdTheme(mode, COLOR_TOKENS, highContrast),
    [mode, highContrast],
  );

  const toggle = useCallback(() => {
    setMode(currentMode === 'dark' ? 'light' : 'dark');
  }, []);
  const setScale = useCallback((next: TextScale) => setTextScale(next), []);

  return {
    mode,
    algorithm: config.algorithm,
    toggle,
    textScale,
    setScale,
    highContrast,
  };
}

// The OS can flip Increase Contrast while the console is open. Keep the theme in step; the stylesheet's
// own media query handles the CSS variables on the same event.
if (typeof window !== 'undefined' && typeof window.matchMedia === 'function') {
  const query = window.matchMedia(CONTRAST_QUERY);
  query.addEventListener('change', (event) => {
    currentHighContrast = event.matches;
    document.documentElement.dataset.contrast = event.matches ? 'more' : 'normal';
    listeners.forEach((listener) => {
      listener();
    });
  });
}
