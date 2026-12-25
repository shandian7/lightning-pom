// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

export const lines = (value: string | undefined): string[] =>
  (value ?? '')
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line.length > 0);
