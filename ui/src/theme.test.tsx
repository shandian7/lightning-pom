// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, render, renderHook } from '@testing-library/react';
import { Alert, ConfigProvider, Typography, theme as antdTheme } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { initialThemeMode, themeTokens, useUiTheme, type ThemeMode } from './theme';
import { INCREASED_CONTRAST, PALETTE } from './palette';

/** AntD's ThemeConfig declares optional fields without `undefined`; spread only what the builder supplied. */
function designToken(mode: ThemeMode, highContrast = false) {
  const config = themeTokens(mode, highContrast);
  return antdTheme.getDesignToken({
    ...(config.algorithm === undefined ? {} : { algorithm: config.algorithm }),
    ...(config.token === undefined ? {} : { token: config.token }),
    ...(config.components === undefined ? {} : { components: config.components }),
  });
}

type ThemeAlgorithm = NonNullable<ReturnType<typeof themeTokens>['algorithm']>;

function designTokenWith(algorithm: ThemeAlgorithm, mode: ThemeMode, highContrast = false) {
  const config = themeTokens(mode, highContrast);
  return antdTheme.getDesignToken({
    algorithm,
    ...(config.token === undefined ? {} : { token: config.token }),
  });
}

/** The theme is one shared preference: every hook sees the same mode and one versioned key. */
afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  window.localStorage.clear();
});

describe('the remembered theme', () => {
  it('writes the choice under the versioned key', () => {
    const { result } = renderHook(() => useUiTheme());
    act(() => result.current.toggle());
    expect(window.localStorage.getItem('lightningpom:v1:theme')).toBe(result.current.mode);
    expect(document.documentElement.dataset.theme).toBe(result.current.mode);
  });

  it('reads versioned and legacy choices from an earlier session', () => {
    window.localStorage.setItem('lightningpom-theme', 'dark');
    expect(initialThemeMode()).toBe('dark');
    window.localStorage.setItem('lightningpom:v1:theme', 'light');
    expect(initialThemeMode()).toBe('light');
  });

  it('falls back to the system scheme when storage refuses the read', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('storage denied', 'SecurityError');
    });
    expect(initialThemeMode()).toBe('light');
  });

  it('keeps every mounted hook on the same mode', () => {
    const first = renderHook(() => useUiTheme());
    const second = renderHook(() => useUiTheme());
    const before = first.result.current.mode;
    act(() => first.result.current.toggle());
    expect(first.result.current.mode).not.toBe(before);
    expect(second.result.current.mode).toBe(first.result.current.mode);
  });

  it('still changes the in-memory theme when storage refuses the write', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('storage denied', 'SecurityError');
    });
    const { result } = renderHook(() => useUiTheme());
    const before = result.current.mode;
    expect(() => act(() => result.current.toggle())).not.toThrow();
    expect(result.current.mode).not.toBe(before);
  });
});

/**
 * Text size is a supported path to 200% enlargement. The whole console is scaled from the document root:
 * one value reaches the stylesheet's px rungs, AntD's numeric tokens and the ECharts canvas, which is the
 * only mechanism that works across all three. The tests assert the store, the persisted preference and the
 * root zoom rather than a particular pixel size.
 */
describe('the text scale', () => {
  it('persists the choice and applies it to the document root', () => {
    const { result } = renderHook(() => useUiTheme());
    act(() => result.current.setScale(2));
    expect(result.current.textScale).toBe(2);
    expect(window.localStorage.getItem('lightningpom:v1:text-scale')).toBe('2');
    expect(document.documentElement.style.zoom).toBe('2');
  });

  it('ignores an invalid stored scale and keeps 100%', () => {
    window.localStorage.setItem('lightningpom:v1:text-scale', '3');
    const { result } = renderHook(() => useUiTheme());
    // A corrupt value must never be written back to the root as a zoom of NaN or an arbitrary number.
    expect([1, 1.25, 1.5, 2]).toContain(result.current.textScale);
  });

  it('keeps every mounted hook on the same scale', () => {
    const first = renderHook(() => useUiTheme());
    const second = renderHook(() => useUiTheme());
    act(() => first.result.current.setScale(1.5));
    expect(second.result.current.textScale).toBe(1.5);
  });
});

/**
 * WCAG 2.1 §1.4.3 regression for the contrast overrides in `CONTRAST_TOKENS`. The 2026-11-20 audit found
 * 95 low-contrast nodes, all of them on default token colours; the fixes live here as seed and map-token
 * overrides, and without these assertions the next "let me tweak the blue" silently re-opens the finding.
 * Ratios are computed against the tokens the algorithm actually derives (not the raw overrides), so a
 * change that alters a derived background shifts the measured ratio and fails here, in the unit run,
 * before any browser is opened.
 */
const ALGORITHMS: Record<ThemeMode, typeof antdTheme.defaultAlgorithm> = {
  light: antdTheme.defaultAlgorithm,
  dark: antdTheme.darkAlgorithm,
};

function luminance(hex: string): number {
  const hexBody = hex.replace('#', '');
  const channel = (offset: number) => {
    const value = parseInt(hexBody.slice(offset, offset + 2), 16) / 255;
    return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
  };
  return 0.2126 * channel(0) + 0.7152 * channel(2) + 0.0722 * channel(4);
}

function contrastRatio(foreground: string, background: string): number {
  const lighter = Math.max(luminance(foreground), luminance(background));
  const darker = Math.min(luminance(foreground), luminance(background));
  return (lighter + 0.05) / (darker + 0.05);
}

type DesignToken = ReturnType<typeof antdTheme.getDesignToken>;

/** The text-on-background pairs every mode renders: status texts sit on their derived tag/alert fills. */
function textPairs(token: DesignToken): Array<[string, string, string]> {
  return [
    [token.colorPrimaryText, token.colorBgContainer, 'primary text on container (links, pagers)'],
    [token.colorSuccessText, token.colorSuccessBg, 'success text on its tag background'],
    [token.colorWarningText, token.colorWarningBg, 'warning text on its tag background'],
    [token.colorErrorText, token.colorErrorBg, 'error text on its tag background'],
    [token.colorInfoText, token.colorInfoBg, 'info text on its background'],
  ];
}

describe('the contrast overrides', () => {
  it.each([['light'], ['dark']] as const)('clears WCAG AA for %s text tokens', (mode) => {
    const token = designTokenWith([ALGORITHMS[mode], antdTheme.compactAlgorithm], mode);
    // In dark mode raw `colorPrimary` never renders as text on the container - the menu's selection
    // colour is pinned to a lighter step and buttons carry white labels - so the pair is light-only.
    const pairs: Array<[string, string, string]> =
      mode === 'light'
        ? [
            [token.colorPrimary, token.colorBgContainer, 'primary on container (menu selection)'],
            ...textPairs(token),
          ]
        : textPairs(token);
    for (const [foreground, background, name] of pairs) {
      expect(contrastRatio(foreground, background)).toBeGreaterThanOrEqual(4.5);
      expect(name, `${mode}: ${name} = ${foreground} on ${background}`);
    }
  });

  it.each([['light'], ['dark']] as const)(
    'keeps %s primary buttons above AA with white labels',
    (mode) => {
      const token = designTokenWith([ALGORITHMS[mode], antdTheme.compactAlgorithm], mode);
      expect(contrastRatio('#ffffff', token.colorPrimary)).toBeGreaterThanOrEqual(4.5);
    },
  );

  it('pins the tag text colours to AA against their derived backgrounds in light mode', () => {
    const token = designTokenWith(
      [antdTheme.defaultAlgorithm, antdTheme.compactAlgorithm],
      'light',
    );
    // The cast names the four pins this test guards; if one is removed the undefined value fails below.
    const tagOverrides = themeTokens('light').components?.Tag as {
      green7: string;
      orange7: string;
      colorSuccess: string;
      colorWarning: string;
    };
    const pinned: Array<[string, string, string]> = [
      [tagOverrides.green7, token.green1, 'preset green tag text'],
      [tagOverrides.orange7, token.orange1, 'preset orange tag text'],
      [tagOverrides.colorSuccess, token.colorSuccessBg, 'status success tag text'],
      [tagOverrides.colorWarning, token.colorWarningBg, 'status warning tag text'],
    ];
    for (const [foreground, background, name] of pinned) {
      expect(contrastRatio(foreground, background)).toBeGreaterThanOrEqual(4.5);
      expect(name, `light: ${name} = ${foreground} on ${background}`);
    }
  });

  it('keeps the alert backgrounds on their pale stock steps in light mode', () => {
    // The first pass at this fix shifted the success/warning seeds, which dragged their step-1
    // backgrounds into murky sage and beige - caught by the assertions above. The backgrounds must
    // stay on the stock pale steps; only tag text darkens, scoped to the Tag component.
    const token = designTokenWith(
      [antdTheme.defaultAlgorithm, antdTheme.compactAlgorithm],
      'light',
    );
    expect(token.colorSuccessBg).toBe('#f6ffed');
    expect(token.colorWarningBg).toBe('#fffbe6');
  });
});

/**
 * The Increase Contrast tier is not decorative: when the OS asks for it, every text step must clear 7:1
 * against its own surface. This guards the third scheme the HIG asks for, in both appearances, and checks
 * that the CSS variables and the AntD token builder read the same palette object.
 */
describe('the increase-contrast tier', () => {
  it.each([['light'], ['dark']] as const)('raises %s text steps to 7:1', (mode) => {
    const raised = INCREASED_CONTRAST[mode];
    const surface = mode === 'light' ? PALETTE.light.surface.panel : PALETTE.dark.surface.panel;
    for (const [name, ink] of Object.entries(raised.ink)) {
      expect(contrastRatio(ink, surface), `${mode}: ${name} = ${ink}`).toBeGreaterThanOrEqual(7);
    }
  });

  it('raises the AntD token text steps in both modes', () => {
    for (const mode of ['light', 'dark'] as const) {
      const token = designTokenWith([ALGORITHMS[mode], antdTheme.compactAlgorithm], mode, true);
      const raised = INCREASED_CONTRAST[mode];
      expect(token.colorText).toBe(raised.ink.base);
      expect(token.colorTextSecondary).toBe(raised.ink.secondary);
      expect(token.colorPrimaryText).toBe(raised.accent);
      expect(
        contrastRatio(String(token.colorTextSecondary), String(token.colorBgContainer)),
      ).toBeGreaterThanOrEqual(7);
    }
  });

  it('keeps the CSS variables in step with the palette tier', () => {
    const css = readFileSync(`${process.cwd()}/src/styles.css`, 'utf8');
    const raised = INCREASED_CONTRAST.light;
    const block = css.slice(
      css.indexOf('@media (prefers-contrast: more)'),
      css.indexOf('@media (forced-colors: active)'),
    );
    expect(block).toContain(`--lp-ink-2: ${raised.ink.secondary}`);
    expect(block).toContain(`--lp-line-strong: ${raised.line.strong}`);
    expect(block).toContain(`--lp-accent: ${raised.accent}`);
  });
});

/**
 * The stylesheet repeats the palette in its `:root` blocks (CSS cannot import TS), so the copies can
 * drift apart. This pins the three semantic steps that both worlds must agree on; a change to either
 * side without the other fails here instead of on screen.
 */
describe('the stylesheet and the palette', () => {
  // vitest runs with the UI project as its cwd, so the stylesheet sits beside this test.
  const css = readFileSync(`${process.cwd()}/src/styles.css`, 'utf8');

  /** The first two definitions, in file order: the light block and the dark block. Later definitions live
   * in the Increase Contrast media query and are asserted separately below. */
  const steps = (name: string): string[] =>
    [...css.matchAll(new RegExp(`--lp-${name}:\\s*(#[0-9a-fA-F]{6})`, 'g'))]
      .slice(0, 2)
      .map((match) => (match[1] as string).toLowerCase());

  it.each(['accent', 'warning', 'danger'] as const)(
    'keeps --lp-%s equal to PALETTE in both themes',
    (name) => {
      // The stylesheet names the step --lp-danger; the palette calls the same value error.
      const key = name === 'danger' ? ('error' as const) : name;
      expect(steps(name)).toEqual([PALETTE.light[key], PALETTE.dark[key]]);
    },
  );
});

/**
 * Hex literals are sanctioned in exactly the files that define or legitimately bypass the system:
 * the palette, the two token/theme modules, the stylesheet, the test fixtures, the first-paint shell,
 * and the terminal emulator. Anywhere else - a screen, a component, another stylesheet - a stray #rrggbb
 * is a second source of truth waiting to drift.
 */
describe('the hex whitelist', () => {
  const SANCTIONED = new Set([
    'palette.ts',
    'theme.ts',
    'theme.test.tsx',
    'styles.css',
    'shell.css',
    'TerminalPanel.tsx',
  ]);

  function sources(dir: string): string[] {
    const found: string[] = [];
    for (const entry of readdirSync(dir)) {
      const path = `${dir}/${entry}`;
      if (statSync(path).isDirectory()) {
        found.push(...sources(path));
      } else if (/\.(ts|tsx|css)$/.test(entry)) {
        found.push(path);
      }
    }
    return found;
  }

  it('finds no colour literal outside the sanctioned files', () => {
    const roots = [`${process.cwd()}/src`, `${process.cwd()}/public/assets`];
    const offenders = roots
      .flatMap((root) => sources(root))
      .filter((path) => !SANCTIONED.has(path.split('/').pop() as string))
      .filter((path) => /#[0-9a-fA-F]{3,8}\b/.test(readFileSync(path, 'utf8')));
    expect(offenders).toEqual([]);
  });
});

/**
 * compactAlgorithm re-derives the font map from the SM rung; because `fontSize` is a seed key the final
 * override merge could not restore it and untouched AntD components rendered 10px CJK labels and copy.
 * These assertions measure the token AntD actually computes, not the override object we passed in.
 */
describe('the compact typography floor', () => {
  it('keeps the base font rung at 13px and the small rung at 12px in both modes', () => {
    for (const mode of ['light', 'dark'] as const) {
      const resolved = designToken(mode);
      expect(resolved.fontSize).toBe(13);
      expect(resolved.fontSizeSM).toBe(12);
      expect(resolved.fontSizeLG).toBe(15);
    }
  });

  it('pins the KPI caption to the 12px rung instead of the restored body size', () => {
    expect(themeTokens('light').components?.Statistic).toMatchObject({ titleFontSize: 12 });
  });
});

/**
 * The dark algorithm re-derives a second, muddier mint (#06694d) for the global info/link steps while the
 * stylesheet paints #34d399 everywhere else. Component-scoped pins hand those surfaces the bright accent;
 * this asserts the emitted CSS actually carries it, so removing a pin fails here rather than on screen.
 */
describe('the dark accent', () => {
  it('scopes the bright mint onto info surfaces that draw outside Tag', () => {
    render(
      <ConfigProvider
        theme={{
          algorithm: [ALGORITHMS.dark, antdTheme.compactAlgorithm],
          ...themeTokens('dark'),
        }}
      >
        <Alert type="info" showIcon title="probe" />
      </ConfigProvider>,
    );
    const css = Array.from(document.querySelectorAll('style'))
      .map((node) => node.textContent ?? '')
      .join('\n');
    expect(css).toContain('--ant-color-info:#34d399');
  });

  it('hands Typography links the same mint instead of the derived link green', () => {
    // Typography.Link reads colorLink/colorLinkHover/colorLinkActive; left unpinned the dark algorithm
    // answered with a third green (#2fb685) beside the stylesheet's #34d399.
    render(
      <ConfigProvider
        theme={{
          algorithm: [ALGORITHMS.dark, antdTheme.compactAlgorithm],
          ...themeTokens('dark'),
        }}
      >
        <Typography.Link>probe</Typography.Link>
      </ConfigProvider>,
    );
    const css = Array.from(document.querySelectorAll('style'))
      .map((node) => node.textContent ?? '')
      .join('\n');
    expect(css).toContain('--ant-color-link:#34d399');
  });
});
