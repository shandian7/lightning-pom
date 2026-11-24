import { cleanup, renderHook } from '@testing-library/react';
import { theme as antdTheme } from 'antd';
import { afterEach, describe, expect, it } from 'vitest';
import { themeTokens, useUiTheme, type ThemeMode } from './theme';

/**
 * The theme and the locale are the two operator preferences kept in localStorage, and the README says the
 * keys are the same shape. The theme key once carried a Unicode ellipsis where "next-t" belonged: reads
 * and writes agreed with each other, so nothing broke at runtime, but the name on disk was not the name
 * the documentation and every future reader expected.
 */
afterEach(() => {
  cleanup();
  window.localStorage.clear();
});

describe('the remembered theme', () => {
  it('writes the choice under the same-shaped key as the locale', () => {
    const { result } = renderHook(() => useUiTheme());
    expect(window.localStorage.getItem('lightningpom-theme')).toBe(result.current.mode);
  });

  it('reads a choice the operator made in an earlier session', () => {
    window.localStorage.setItem('lightningpom-theme', 'dark');
    const { result } = renderHook(() => useUiTheme());
    expect(result.current.mode).toBe('dark');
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
    const token = antdTheme.getDesignToken({
      algorithm: [ALGORITHMS[mode], antdTheme.compactAlgorithm],
      token: themeTokens(mode).token,
    });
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
      const token = antdTheme.getDesignToken({
        algorithm: [ALGORITHMS[mode], antdTheme.compactAlgorithm],
        token: themeTokens(mode).token,
      });
      expect(contrastRatio('#ffffff', token.colorPrimary)).toBeGreaterThanOrEqual(4.5);
    },
  );

  it('pins the tag text colours to AA against their derived backgrounds in light mode', () => {
    const token = antdTheme.getDesignToken({
      algorithm: [antdTheme.defaultAlgorithm, antdTheme.compactAlgorithm],
      token: themeTokens('light').token,
    });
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
    const token = antdTheme.getDesignToken({
      algorithm: [antdTheme.defaultAlgorithm, antdTheme.compactAlgorithm],
      token: themeTokens('light').token,
    });
    expect(token.colorSuccessBg).toBe('#f6ffed');
    expect(token.colorWarningBg).toBe('#fffbe6');
  });
});
