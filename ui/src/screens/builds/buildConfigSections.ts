export const BUILD_CONFIG_SECTIONS = ['runs', 'hook', 'release'] as const;
export type BuildConfigSection = (typeof BUILD_CONFIG_SECTIONS)[number];

export function buildConfigSectionOf(value: string | undefined): BuildConfigSection {
  return (BUILD_CONFIG_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as BuildConfigSection)
    : 'runs';
}
