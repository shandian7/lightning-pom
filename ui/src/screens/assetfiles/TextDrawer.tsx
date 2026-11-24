import { SaveOutlined } from '@ant-design/icons';
import { Alert, Button, Drawer, Input, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  isFailure,
  readAssetFileText,
  writeAssetFileText,
  type AssetTextFile,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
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
  const onText = report('asset-file');
  const [text, setText] = useState<AssetTextFile | null>(null);
  const [draft, setDraft] = useState('');
  const [conflict, setConflict] = useState(false);
  const [saving, setSaving] = useState(false);

  const readText = useCallback(
    async (target: string) => {
      const answer = await readAssetFileText(assetId, target);
      onLoaded();
      if (isFailure(answer)) {
        onText(answer);
        return;
      }
      onText(null);
      setText(answer);
      setDraft(answer.content);
      setConflict(false);
    },
    [assetId, onLoaded, onText],
  );

  useEffect(() => {
    if (path === null) {
      setText(null);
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
      onText(answer);
      if (answer.code === 'CONFLICT') {
        setConflict(true);
      }
      return;
    }
    onText(null);
    setConflict(false);
    setText({ ...text, content: draft, sha256: answer.sha256, size: answer.size });
    onSaved(text.path);
  }, [assetId, draft, onSaved, onText, text]);

  return (
    <Drawer
      title={text?.path ?? t('assets.files.textTitle')}
      open={text !== null}
      size={820}
      onClose={onClose}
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
      {text === null ? null : (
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
