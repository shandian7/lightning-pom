/**
 * The console's hex values, in one place.
 *
 * The stylesheet paints these same steps from `--lp-*` variables and antd derives its own tokens from the
 * seeds in `theme.ts`; before this module the two worlds each kept a second copy of the mint/success/
 * warning/error ramp, and "tweak the brand once" silently missed one of them. Components read the values
 * they need from here; nothing outside this file spells these hexes.
 */
export const PALETTE = {
  light: {
    accent: '#047857',
    success: '#237804',
    warning: '#874d00',
    error: '#cf1322',
    muted: '#71717a',
  },
  dark: {
    accent: '#34d399',
    success: '#95de64',
    warning: '#ffc53d',
    error: '#ff7875',
    muted: '#a1a1aa',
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
