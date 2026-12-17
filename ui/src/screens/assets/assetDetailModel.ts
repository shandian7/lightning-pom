export const ASSET_SECTIONS = ['connection', 'terminal', 'files'] as const;
export type AssetSection = (typeof ASSET_SECTIONS)[number];

export function assetSectionOf(value: string | undefined): AssetSection {
  return (ASSET_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as AssetSection)
    : 'connection';
}
