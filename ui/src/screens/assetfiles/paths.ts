// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AssetFileType } from '../../api/api';

/** POSIX join for the places this screen names a child; the control plane normalises it again. */
export function join(directory: string, name: string): string {
  return directory === '/' ? `/${name}` : `${directory}/${name}`;
}

export function crumbs(path: string): { label: string; path: string }[] {
  const parts = path.split('/').filter((part) => part.length > 0);
  const items = [{ label: '/', path: '/' }];
  let current = '';
  for (const part of parts) {
    current += `/${part}`;
    items.push({ label: part, path: current });
  }
  return items;
}

export function typeKey(type: AssetFileType) {
  switch (type) {
    case 'DIR':
      return 'assets.files.type.dir' as const;
    case 'LINK':
      return 'assets.files.type.link' as const;
    case 'FILE':
      return 'assets.files.type.file' as const;
    default:
      return 'assets.files.type.other' as const;
  }
}

/** The three archive shapes extraction accepts; the name decides, exactly as the gateway does. */
export function isArchive(name: string): boolean {
  const lower = name.toLowerCase();
  return lower.endsWith('.zip') || lower.endsWith('.tar.gz') || lower.endsWith('.tgz');
}

/** The readable form of a three-digit octal mode: 644 reads rw-r--r--. */
export function rwxOf(mode: string): string {
  if (!/^[0-7]{3}$/.test(mode)) {
    return '—';
  }
  return mode
    .split('')
    .map((digit) => {
      const bits = Number.parseInt(digit, 8);
      return `${bits & 4 ? 'r' : '-'}${bits & 2 ? 'w' : '-'}${bits & 1 ? 'x' : '-'}`;
    })
    .join('');
}
