// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

export const MACHINE_SECTIONS = [
  'overview',
  'commands',
  'services',
  'docker',
  'files',
  'transfers',
  'metrics',
] as const;
export type MachineSection = (typeof MACHINE_SECTIONS)[number];

export function machineSectionOf(value: string | undefined): MachineSection {
  return (MACHINE_SECTIONS as readonly string[]).includes(value ?? '')
    ? (value as MachineSection)
    : 'overview';
}
