// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  chmodAssetEntry,
  mkdirAssetDirectory,
  renameAssetEntry,
  type AssetFileEntry,
} from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { join, rwxOf } from './paths';

export { CompressModal, ExtractModal } from './ArchiveModals';

/**
 * The three entry dialogs: mkdir, rename and chmod. Each owns its input, its busy flag
 * and its write, and tells the screen only the outcome it should announce - the same self-contained shape
 * as the text drawer. A refusal goes to the screen's read slot, exactly as the inline versions did.
 */

export function NewDirModal(props: {
  assetId: string;
  directory: string;
  open: boolean;
  onClose: () => void;
  onCreated: (name: string) => void;
}) {
  const { assetId, directory, open, onClose, onCreated } = props;
  const writeFailure = useLocalWriteFailure(useReporter(), 'asset-files-write');
  const [name, setName] = useState('');
  const [busy, setBusy] = useState(false);
  const requestClose = useDirtyClose(open && name.trim().length > 0, onClose);

  useEffect(() => {
    if (open) {
      setName('');
    }
  }, [open]);

  const create = useCallback(async () => {
    const trimmed = name.trim();
    if (trimmed.length === 0) {
      return;
    }
    // confirmLoading disables the OK button, but Enter in the field still calls this: ignore a second
    // submit while the first is in flight.
    if (busy) {
      return;
    }
    setBusy(true);
    const answer = await mkdirAssetDirectory(assetId, join(directory, trimmed));
    setBusy(false);
    if (answer !== true) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    onCreated(trimmed);
  }, [assetId, busy, directory, name, onCreated, writeFailure.note]);

  return (
    <Modal
      title={t('assets.files.newDir')}
      open={open}
      okText={t('assets.files.create')}
      cancelText={t('common.cancel')}
      confirmLoading={busy}
      onOk={() => void create()}
      onCancel={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Input
        value={name}
        placeholder={t('assets.files.newDirName')}
        onChange={(event) => setName(event.target.value)}
        onPressEnter={() => void create()}
      />
    </Modal>
  );
}

export function RenameModal(props: {
  assetId: string;
  directory: string;
  entry: AssetFileEntry | null;
  onClose: () => void;
  onRenamed: (from: string, to: string) => void;
}) {
  const { assetId, directory, entry, onClose, onRenamed } = props;
  const writeFailure = useLocalWriteFailure(useReporter(), 'asset-files-write');
  const [newName, setNewName] = useState('');
  const [busy, setBusy] = useState(false);
  const requestClose = useDirtyClose(entry !== null && newName !== entry.name, onClose);

  useEffect(() => {
    setNewName(entry?.name ?? '');
  }, [entry]);

  const rename = useCallback(async () => {
    if (entry === null || newName.trim().length === 0) {
      return;
    }
    // confirmLoading disables the OK button, but Enter in the field still calls this: ignore a second
    // submit while the first is in flight.
    if (busy) {
      return;
    }
    setBusy(true);
    const answer = await renameAssetEntry(assetId, join(directory, entry.name), newName.trim());
    setBusy(false);
    if (answer !== true) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    onRenamed(entry.name, newName.trim());
  }, [assetId, busy, directory, entry, newName, writeFailure.note, onRenamed]);

  return (
    <Modal
      title={t('assets.files.renameTitle')}
      open={entry !== null}
      okText={t('assets.files.rename')}
      cancelText={t('common.cancel')}
      confirmLoading={busy}
      okButtonProps={{ disabled: newName.trim().length === 0 }}
      onOk={() => void rename()}
      onCancel={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Input
        value={newName}
        onChange={(event) => setNewName(event.target.value)}
        onPressEnter={() => void rename()}
      />
    </Modal>
  );
}

export function ChmodModal(props: {
  assetId: string;
  directory: string;
  entry: AssetFileEntry | null;
  onClose: () => void;
  onDone: (name: string, mode: string) => void;
}) {
  const { assetId, directory, entry, onClose, onDone } = props;
  const writeFailure = useLocalWriteFailure(useReporter(), 'asset-files-write');
  const [mode, setMode] = useState('');
  const [busy, setBusy] = useState(false);
  const requestClose = useDirtyClose(
    entry !== null && mode !== (entry.mode ?? '0644').slice(-3),
    onClose,
  );

  useEffect(() => {
    setMode((entry?.mode ?? '0644').slice(-3));
  }, [entry]);

  const chmod = useCallback(async () => {
    if (entry === null || !/^[0-7]{3}$/.test(mode)) {
      return;
    }
    // confirmLoading disables the OK button, but Enter in the field still calls this: ignore a second
    // submit while the first is in flight.
    if (busy) {
      return;
    }
    setBusy(true);
    const answer = await chmodAssetEntry(assetId, join(directory, entry.name), `0${mode}`);
    setBusy(false);
    if (answer !== true) {
      writeFailure.note(answer);
      return;
    }
    writeFailure.note(null);
    onDone(entry.name, `0${mode}`);
  }, [assetId, busy, directory, entry, mode, onDone, writeFailure.note]);

  return (
    <Modal
      title={t('assets.files.chmodTitle', { name: entry?.name ?? '' })}
      open={entry !== null}
      okText={t('assets.files.save')}
      cancelText={t('common.cancel')}
      confirmLoading={busy}
      okButtonProps={{ disabled: !/^[0-7]{3}$/.test(mode) }}
      onOk={() => void chmod()}
      onCancel={requestClose}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      <Space orientation="vertical" size={10} style={{ width: '100%' }}>
        <Typography.Text type="secondary">
          {t('assets.files.chmodOwner', {
            owner: entry?.owner ?? '—',
            group: entry?.group ?? '—',
          })}
        </Typography.Text>
        <Input
          value={mode}
          maxLength={3}
          placeholder={t('assets.files.chmodLabel')}
          onChange={(event) => setMode(event.target.value.trim())}
          onPressEnter={() => void chmod()}
        />
        <Typography.Text type="secondary">
          {t('assets.files.chmodPreview', { rwx: rwxOf(mode) })}
        </Typography.Text>
        {mode.length === 3 && /^[0-7]{3}$/.test(mode) && (Number(mode[2]) & 2) !== 0 ? (
          <Typography.Text type="warning">{t('assets.files.chmodWorldWrite')}</Typography.Text>
        ) : null}
      </Space>
    </Modal>
  );
}
