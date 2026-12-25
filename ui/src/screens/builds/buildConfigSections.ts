// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

export const BUILD_CONFIG_SECTIONS = ['runs', 'hook', 'release'] as const;
export type BuildConfigSection = (typeof BUILD_CONFIG_SECTIONS)[number];

export function buildConfigSectionOf(value: string | undefined): BuildConfigSection {
  return (BUILD_CONFIG_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as BuildConfigSection)
    : 'runs';
}
