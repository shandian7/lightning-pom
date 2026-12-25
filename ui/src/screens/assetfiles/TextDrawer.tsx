// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { SaveOutlined } from '@ant-design/icons';
import { Alert, Button, Drawer, Input, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  isFailure,
  readAssetFileText,
  writeAssetFileText,
  type AssetTextFile,
} from '../../api/api';
import { useReport, useReporter } from '../../components/FailureReporter';
import { InlineFailures } from '../../components/InlineFailures';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { escalatedFailure } from '../../components/failurePolicy';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

/**
 * The text editor drawer: owns the read, the draft and the save, following the same
 * self-contained shape as the script run drawer. The save carries the digest it read, so a body somebody
 * else changed is refused (CONFLICT) rather than overwritten; the screen is told only when a save lands.
 */
export function TextDrawer(props: {
  assetId: string;
  path: string | null;
  /** MANAGE_FILES: without it the drawer is a reader, and the save button is not offered. */
  canWrite: boolean;
  onClose: () => void;
  onSaved: (path: string) => void;
  onLoaded: () => void;
}) {
  const { assetId, path, canWrite, onClose, onSaved, onLoaded } = props;
  const onRead = useReport('asset-file');
  // The save failure stays in the drawer: a global alert can sit behind the portal or off-screen.
  const writeFailure = useLocalWriteFailure(useReporter(), 'asset-file-write');
  const [text, setText] = useState<AssetTextFile | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [draft, setDraft] = useState('');
  const [conflict, setConflict] = useState(false);
  const [saving, setSaving] = useState(false);

  const readText = useCallback(
    async (target: string) => {
      const answer = await readAssetFileText(assetId, target);
      onLoaded();
      if (isFailure(answer)) {
        setReadFailure(answer);
        onRead(escalatedFailure([answer]));
        return;
      }
      setReadFailure(null);
      onRead(null);
      setText(answer);
      setDraft(answer.content);
      setConflict(false);
    },
    [assetId, onLoaded, onRead, setReadFailure],
  );

  useEffect(() => {
    if (path === null) {
      setText(null);
      setReadFailure(null);
      return;
    }
    void readText(path);
  }, [path, readText, setReadFailure]);

  const saveText = useCallback(async () => {
    if (text === null) {
      return;
    }
    setSaving(true);
    const answer = await writeAssetFileText(assetId, text.path, draft, text.sha256);
    setSaving(false);
    if (isFailure(answer)) {
      writeFailure.note(answer);
      if (answer.code === 'CONFLICT') {
        setConflict(true);
      }
      return;
    }
    writeFailure.note(null);
    setConflict(false);
    setText({ ...text, content: draft, sha256: answer.sha256, size: answer.size });
    onSaved(text.path);
  }, [assetId, draft, onSaved, writeFailure.note, text]);

  // A draft that differs from the read text is unsaved work; the X, the mask, Esc, a route change and
  // browser Back all land on the same shared question, so none can silently throw an edit away.
  const dirty = text !== null && draft !== text.content;
  const requestClose = useDirtyClose(dirty, onClose);

  return (
    <Drawer
      title={text?.path ?? path ?? t('assets.files.textTitle')}
      open={path !== null}
      size={820}
      onClose={requestClose}
      extra={
        text === null || !canWrite ? null : (
          <Button
            type="primary"
            size="small"
            icon={<SaveOutlined />}
            loading={saving}
            onClick={() => void saveText()}
          >
            {t('assets.files.save')}
          </Button>
        )
      }
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
      {text === null ? (
        // The drawer opened on the path, so a refused read has a place to say so and a retry beside it.
        path === null ? null : (
          <InlineFailures failures={[readFailure]} onRetry={() => void readText(path)} />
        )
      ) : (
        <Space orientation="vertical" size={12} style={{ width: '100%' }}>
          <Space size={12} wrap>
            <Typography.Text type="secondary">
              {t('assets.files.textStats', { size: text.size, mode: text.mode ?? '—' })}
            </Typography.Text>
            <Typography.Text code copyable={{ text: text.sha256 }}>
              {text.sha256}
            </Typography.Text>
          </Space>
          {conflict ? (
            <Alert
              type="warning"
              showIcon
              title={t('assets.files.conflict')}
              action={
                <Button size="small" onClick={() => void readText(text.path)}>
                  {t('assets.files.reread')}
                </Button>
              }
            />
          ) : null}
          <Input.TextArea
            value={draft}
            readOnly={!canWrite}
            onChange={(event) => setDraft(event.target.value)}
            spellCheck={false}
            autoSize={{ minRows: 16, maxRows: 32 }}
            style={{ fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace' }}
          />
        </Space>
      )}
    </Drawer>
  );
}
