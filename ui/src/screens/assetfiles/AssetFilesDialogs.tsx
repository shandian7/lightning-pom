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
        onClose={() => files.setTextPath(null)}
        onSaved={files.onSaved}
        onLoaded={files.onLoaded}
      />
      <NewDirModal
        assetId={assetId}
        directory={files.directory}
        open={files.newDirOpen}
        onClose={() => files.setNewDirOpen(false)}
        onCreated={files.onCreated}
      />
      <RenameModal
        assetId={assetId}
        directory={files.directory}
        entry={files.renaming}
        onClose={() => files.setRenaming(null)}
        onRenamed={files.onRenamed}
      />
      <ChmodModal
        assetId={assetId}
        directory={files.directory}
        entry={files.chmodTarget}
        onClose={() => files.setChmodTarget(null)}
        onDone={files.onChmodDone}
      />
      <ExtractModal
        assetId={assetId}
        directory={files.directory}
        entry={files.extractTarget}
        onClose={() => files.setExtractTarget(null)}
        onDone={files.onExtracted}
      />
      <CompressModal
        assetId={assetId}
        directory={files.directory}
        open={files.compressOpen}
        entries={files.selectedEntries}
        onClose={() => files.setCompressOpen(false)}
        onDone={files.onCompressed}
      />
    </>
  );
}
