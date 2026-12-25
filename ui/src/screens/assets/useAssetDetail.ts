// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useRef, useState } from 'react';
import {
  deleteAsset,
  isFailure,
  probeAsset,
  readAsset,
  resetAssetHostKey,
  updateAsset,
  type AssetView,
  type Failure,
} from '../../api/api';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { assetWriteRequest, type AssetForm } from './AssetDrawer';

/** The asset detail page's read, probe, host-key reset, edit and delete; the view arranges header and tabs. */
export function useAssetDetail(props: {
  assetId: string;
  initialAsset: AssetView | null;
  onBack: () => void;
  onListChanged: () => void;
}) {
  const { assetId, initialAsset } = props;
  const onRead = useReport('asset-detail');
  const [asset, setAsset] = useState<AssetView | null>(() =>
    initialAsset !== null && initialAsset.id === assetId ? initialAsset : null,
  );
  const [loading, setLoading] = useState(asset === null);
  const [readFailures, setReadFailures] = useState<{ asset?: Failure }>({});
  const [readEpoch, setReadEpoch] = useState(0);
  const [busy, setBusy] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [editing, setEditing] = useState(false);
  const attempted = useRef<string | null>(null);

  // The list already holds the row when the operator clicked it. A direct link has no row, so it reads the
  // one asset; either way an updated list can hand a newer copy of the same asset.
  useEffect(() => {
    if (initialAsset !== null && initialAsset.id === assetId) {
      setAsset(initialAsset);
      setLoading(false);
    }
  }, [assetId, initialAsset]);

  useEffect(() => {
    if (asset !== null && asset.id === assetId) {
      setLoading(false);
      return;
    }
    // One read per id. A failed read is an answer too; without this guard the null it leaves behind is a
    // dependency change that would ask the same unreadable id again forever.
    if (attempted.current === assetId) {
      return;
    }
    attempted.current = assetId;
    let live = true;
    setLoading(true);
    void readAsset(assetId).then((answer) => {
      if (!live) {
        return;
      }
      setLoading(false);
      if (isFailure(answer)) {
        setReadFailures({ asset: answer });
        // The page keeps its own copy of the refusal; only a shell decision goes further.
        onRead(escalatedFailure([answer]));
        setAsset(null);
        return;
      }
      setReadFailures({});
      onRead(null);
      setAsset(answer);
    });
    return () => {
      live = false;
    };
  }, [asset, onRead, assetId, readEpoch]);

  // A retry is the same read, asked again: the one-per-id guard is what a retry has to lift.
  const retryRead = () => {
    attempted.current = null;
    setReadEpoch((value) => value + 1);
  };

  const onProbe = async () => {
    if (asset === null) {
      return;
    }
    setBusy(`probe:${asset.id}`);
    const answer = await probeAsset(asset.id);
    setBusy(null);
    if (isFailure(answer)) {
      onRead(answer);
      return;
    }
    onRead(null);
    setNotice(
      t(answer.pinnedNow ? 'assets.probePinned' : 'assets.probeMatched', {
        fingerprint: answer.hostKeyFingerprint,
      }),
    );
    setAsset({ ...asset, hostKeyFingerprint: answer.hostKeyFingerprint });
    props.onListChanged();
  };

  const onReset = async () => {
    if (asset === null) {
      return;
    }
    setBusy(`reset:${asset.id}`);
    const answer = await resetAssetHostKey(asset.id);
    setBusy(null);
    if (answer !== true) {
      onRead(answer);
      return;
    }
    onRead(null);
    setNotice(t('assets.resetDone'));
    setAsset({ ...asset, hostKeyFingerprint: null });
    props.onListChanged();
  };

  const onSave = async (values: AssetForm) => {
    if (asset === null) {
      return;
    }
    setBusy('save');
    const answer = await updateAsset(asset.id, assetWriteRequest(values));
    setBusy(null);
    if (isFailure(answer)) {
      onRead(answer);
      return;
    }
    onRead(null);
    setNotice(t('assets.updated', { name: answer.name }));
    setAsset(answer);
    setEditing(false);
    props.onListChanged();
  };

  const onDelete = async () => {
    if (asset === null) {
      return;
    }
    setBusy(`delete:${asset.id}`);
    const answer = await deleteAsset(asset.id);
    setBusy(null);
    if (answer !== true) {
      onRead(answer);
      return;
    }
    onRead(null);
    props.onListChanged();
    props.onBack();
  };

  return {
    asset,
    loading,
    readFailures,
    busy,
    notice,
    setNotice,
    editing,
    setEditing,
    retryRead,
    onProbe,
    onReset,
    onSave,
    onDelete,
  };
}

export type AssetDetailModel = ReturnType<typeof useAssetDetail>;
