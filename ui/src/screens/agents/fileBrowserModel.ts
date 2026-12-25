// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

export function when(millis: number): string {
  return millis > 0 ? new Date(millis).toLocaleString() : '—';
}

export function humanSize(bytes: number): string {
  if (bytes < 1024) {
    return `${bytes} B`;
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KiB`;
  }
  return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`;
}
