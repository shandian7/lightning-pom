// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Checkbox, Input, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  compressAssetFiles,
  extractAssetFile,
  isFailure,
  type AssetExtractReport,
  type AssetFileEntry,
  type AssetWritten,
} from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { join } from './paths';

/** One archive into an existing directory; the target defaults to the directory being browsed. */
export function ExtractModal(props: {
  assetId: string;
  directory: string;
  entry: AssetFileEntry | null;
  onClose: () => void;
  onDone: (report: AssetExtractReport) => void;
}) {
  const { assetId, directory, entry, onClose, onDone } = props;
  const writeFailure = useLocalWriteFailure(useReporter(), 'asset-files-write');
  const [target, setTarget] = useState('');
  const [replace, setReplace] = useState(false);
  const [busy, setBusy] = useState(false);
  const requestClose = useDirtyClose(entry !== null && (target !== directory || replace), onClose);

  useEffect(() => {
    if (entry !== null) {
      setTarget(directory);
      setReplace(false);
    }
  }, [directory, entry]);

  const extract = useCallback(async () => {
    if (entry === null || target.trim().length === 0) {
      return;
    }
    // confirmLoading disables the OK button, but Enter in the field still calls this: ignore a second
    // submit while the first is in flight.
    if (busy) {
      return;
    }
    setBusy(true);
    const answer = await extractAssetFile(
      assetId,
      join(directory, entry.name),
      target.trim(),
      replace,
    );
    setBusy(false);
    if (isFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    onDone(answer);
  }, [assetId, busy, directory, entry, onDone, writeFailure.note, replace, target]);

  return (
    <Modal
      title={t('assets.files.extractTitle', { name: entry?.name ?? '' })}
      open={entry !== null}
      okText={t('assets.files.extract')}
      cancelText={t('common.cancel')}
      confirmLoading={busy}
      okButtonProps={{ disabled: target.trim().length === 0 }}
      onOk={() => void extract()}
      onCancel={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Space orientation="vertical" size={10} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('assets.files.extractBody')}</Typography.Text>
        <Input
          value={target}
          placeholder={t('assets.files.extractTarget')}
          onChange={(event) => setTarget(event.target.value)}
          onPressEnter={() => void extract()}
        />
        <Checkbox checked={replace} onChange={(event) => setReplace(event.target.checked)}>
          {t('assets.files.uploadReplace')}
        </Checkbox>
      </Space>
    </Modal>
  );
}

/** Selected entries into one zip; entry names are relative to the zip's parent directory. */
export function CompressModal(props: {
  assetId: string;
  directory: string;
  open: boolean;
  entries: AssetFileEntry[];
  onClose: () => void;
  onDone: (written: AssetWritten) => void;
}) {
  const { assetId, directory, open, entries, onClose, onDone } = props;
  const writeFailure = useLocalWriteFailure(useReporter(), 'asset-files-write');
  const [target, setTarget] = useState('');
  const [replace, setReplace] = useState(false);
  const [busy, setBusy] = useState(false);
  const requestClose = useDirtyClose(
    open && (target !== join(directory, 'archive.zip') || replace),
    onClose,
  );

  useEffect(() => {
    if (open) {
      setTarget(join(directory, 'archive.zip'));
      setReplace(false);
    }
  }, [directory, open]);

  const compress = useCallback(async () => {
    if (entries.length === 0 || target.trim().length === 0) {
      return;
    }
    // confirmLoading disables the OK button, but Enter in the field still calls this: ignore a second
    // submit while the first is in flight.
    if (busy) {
      return;
    }
    setBusy(true);
    const answer = await compressAssetFiles(
      assetId,
      entries.map((entry) => join(directory, entry.name)),
      target.trim(),
      replace,
    );
    setBusy(false);
    if (isFailure(answer)) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    onDone(answer);
  }, [assetId, busy, directory, entries, onDone, writeFailure.note, replace, target]);

  return (
    <Modal
      title={t('assets.files.compressTitle', { count: entries.length })}
      open={open}
      okText={t('assets.files.compress')}
      cancelText={t('common.cancel')}
      confirmLoading={busy}
      okButtonProps={{ disabled: entries.length === 0 || target.trim().length === 0 }}
      onOk={() => void compress()}
      onCancel={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Space orientation="vertical" size={10} style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('assets.files.compressBody')}</Typography.Text>
        <Input
          value={target}
          placeholder={t('assets.files.compressTarget')}
          onChange={(event) => setTarget(event.target.value)}
          onPressEnter={() => void compress()}
        />
        <Checkbox checked={replace} onChange={(event) => setReplace(event.target.checked)}>
          {t('assets.files.uploadReplace')}
        </Checkbox>
      </Space>
    </Modal>
  );
}
