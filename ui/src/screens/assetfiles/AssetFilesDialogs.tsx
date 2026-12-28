// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ChmodModal, CompressModal, ExtractModal, NewDirModal, RenameModal } from './EntryModals';
import { TextDrawer } from './TextDrawer';
import type { AssetFilesModel } from './useAssetFiles';

export function AssetFilesDialogs(props: { assetId: string; files: AssetFilesModel }) {
  const { assetId, files } = props;
  return (
    <>
      <TextDrawer
        assetId={assetId}
        path={files.textPath}
        canWrite={files.canWrite}
        onClose={() => files.setOverlay(null)}
        onSaved={files.onSaved}
        onLoaded={files.onLoaded}
      />
      <NewDirModal
        assetId={assetId}
        directory={files.directory}
        open={files.newDirOpen}
        onClose={() => files.setOverlay(null)}
        onCreated={files.onCreated}
      />
      <RenameModal
        assetId={assetId}
        directory={files.directory}
        entry={files.renaming}
        onClose={() => files.setOverlay(null)}
        onRenamed={files.onRenamed}
      />
      <ChmodModal
        assetId={assetId}
        directory={files.directory}
        entry={files.chmodTarget}
        onClose={() => files.setOverlay(null)}
        onDone={files.onChmodDone}
      />
      <ExtractModal
        assetId={assetId}
        directory={files.directory}
        entry={files.extractTarget}
        onClose={() => files.setOverlay(null)}
        onDone={files.onExtracted}
      />
      <CompressModal
        assetId={assetId}
        directory={files.directory}
        open={files.compressOpen}
        entries={files.selectedEntries}
        onClose={() => files.setOverlay(null)}
        onDone={files.onCompressed}
      />
    </>
  );
}
