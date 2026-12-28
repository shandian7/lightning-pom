// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AssetFileEntry } from '../../api/api';

/**
 * The file manager's dialogs are modal and mutually exclusive: opening one replaces whichever was open.
 * One discriminated overlay state models that directly instead of six independent booleans/targets.
 */
export type AssetFilesOverlay =
  | { kind: 'newDir' }
  | { kind: 'compress' }
  | { kind: 'text'; path: string }
  | { kind: 'rename'; entry: AssetFileEntry }
  | { kind: 'chmod'; entry: AssetFileEntry }
  | { kind: 'extract'; entry: AssetFileEntry }
  | null;

/** Projects the overlay union into the props each dialog expects. */
export function overlayView(overlay: AssetFilesOverlay) {
  return {
    textPath: overlay?.kind === 'text' ? overlay.path : null,
    newDirOpen: overlay?.kind === 'newDir',
    renaming: overlay?.kind === 'rename' ? overlay.entry : null,
    chmodTarget: overlay?.kind === 'chmod' ? overlay.entry : null,
    extractTarget: overlay?.kind === 'extract' ? overlay.entry : null,
    compressOpen: overlay?.kind === 'compress',
  };
}
