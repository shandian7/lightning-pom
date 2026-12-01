import { SaveOutlined } from '@ant-design/icons';
import { Alert, Button, Drawer, Input, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  isFailure,
  readAssetFileText,
  writeAssetFileText,
  type AssetTextFile,
  type Failure,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';

/**
 * The text editor drawer (M2, 2026-11-12): owns the read, the draft and the save, following the same
 * self-contained shape as the script run drawer. The save carries the digest it read, so a body somebody
 * else changed is refused (CONFLICT) rather than overwritten; the screen is told only when a save lands.
 */
export function TextDrawer(props: {
  assetId: string;
  path: string | null;
  report: Reporter;
  onClose: () => void;
  onSaved: (path: string) => void;
  onLoaded: () => void;
}) {
  const { assetId, path, report, onClose, onSaved, onLoaded } = props;
  const onRead = report('asset-file');
  // The save is a write and keeps the global slot; only the file's own read stays in the drawer.
  const onWrite = report('asset-file-write');
  const [text, setText] = useState<AssetTextFile | null>(null);
  const [readFailure, setReadFailure] = useState<Failure | null>(null);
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
    [assetId, onLoaded, onRead],
  );

  useEffect(() => {
    if (path === null) {
      setText(null);
      setReadFailure(null);
      return;
    }
    void readText(path);
  }, [path, readText]);

  const saveText = useCallback(async () => {
    if (text === null) {
      return;
    }
    setSaving(true);
    const answer = await writeAssetFileText(assetId, text.path, draft, text.sha256);
    setSaving(false);
    if (isFailure(answer)) {
      onWrite(answer);
      if (answer.code === 'CONFLICT') {
        setConflict(true);
      }
      return;
    }
    onWrite(null);
    setConflict(false);
    setText({ ...text, content: draft, sha256: answer.sha256, size: answer.size });
    onSaved(text.path);
  }, [assetId, draft, onSaved, onWrite, text]);

  // A draft that differs from the read text is unsaved work; the X, the mask and Esc all land here, so
  // none of them can silently throw an edit away.
  const dirty = text !== null && draft !== text.content;
  const requestClose = useCallback(() => {
    if (!dirty) {
      onClose();
      return;
    }
    Modal.confirm({
      title: t('assets.files.discardTitle'),
      content: t('assets.files.discardBody'),
      okText: t('assets.files.discardOk'),
      okButtonProps: { danger: true },
      cancelText: t('common.rethink'),
      onOk: onClose,
    });
  }, [dirty, onClose]);

  return (
    <Drawer
      title={text?.path ?? path ?? t('assets.files.textTitle')}
      open={path !== null}
      size={820}
      onClose={requestClose}
      extra={
        text === null ? null : (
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
