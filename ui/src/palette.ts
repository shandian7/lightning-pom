/**
 * The console's colour values, in one place.
 *
 * Three surfaces read colour - the stylesheet (`--lp-*` variables), antd's tokens (`theme.ts`), and the
 * charts - and each must land on the same step. Before this module the worlds each kept a second copy
 * of the ramps, and "tweak the brand once" silently missed one. So the canonical values live here; the
 * stylesheet repeats them in its `:root` blocks (CSS cannot import TS), and `theme.test.tsx` asserts
 * the two copies still agree, so drift fails the unit run instead of the eye.
 */
export const PALETTE = {
  light: {
    accent: '#047857',
    /** Solid fills (primary buttons, skip link): deep in both modes, so white labels pass AA. */
    accentStrong: '#047857',
    success: '#237804',
    warning: '#874d00',
    error: '#cf1322',
    muted: '#71717a',
    /** Preset tag steps with no stock ramp pass: gold ("已密封") and volcano. */
    gold: '#874d00',
    volcano: '#ad2102',
    /** Info text on the ramp-derived info fill (a mid green, unlike the quiet nav tint). */
    infoInk: '#044c37',
    /** Text steps, strongest first; quaternary is placeholders and disabled text. */
    ink: {
      base: '#18181b',
      secondary: '#52525b',
      tertiary: '#5f5f68',
      quaternary: '#6b6b74',
    },
    surface: {
      bg: '#f7f7f8',
      panel: '#ffffff',
      panel2: '#f2f2f4',
      field: '#ffffff',
    },
    line: {
      base: '#e4e4e7',
      strong: '#8a8a92',
      subtle: '#efeff1',
    },
    /** Quiet fills behind status text: tag chips, attention rows. */
    soft: {
      info: '#e6f2f0',
      success: '#e3efe0',
      warning: '#f5ecd9',
      error: '#fdeceb',
    },
  },
  dark: {
    accent: '#34d399',
    accentStrong: '#047857',
    success: '#95de64',
    warning: '#ffc53d',
    error: '#ff7875',
    muted: '#a1a1aa',
    gold: '#ffc53d',
    volcano: '#ff7875',
    infoInk: '#34d399',
    ink: {
      base: '#fafafa',
      secondary: '#a1a1aa',
      tertiary: '#8b8b93',
      quaternary: '#7e7e87',
    },
    surface: {
      bg: '#09090b',
      panel: '#131316',
      panel2: '#1a1a1e',
      field: '#0e0e11',
    },
    line: {
      base: '#27272a',
      strong: '#6b6b74',
      subtle: '#232326',
    },
    soft: {
      info: '#0e1f1a',
      success: '#152413',
      warning: '#2a2110',
      error: '#2c1618',
    },
  },
} as const;

export type PaletteMode = keyof typeof PALETTE;

/** An alpha step over a palette colour, for series ramps and quiet fills. */
export function withAlpha(hex: string, alpha: number): string {
  const body = hex.replace('#', '');
  const red = parseInt(body.slice(0, 2), 16);
  const green = parseInt(body.slice(2, 4), 16);
  const blue = parseInt(body.slice(4, 6), 16);
  return `rgba(${red},${green},${blue},${alpha})`;
}
