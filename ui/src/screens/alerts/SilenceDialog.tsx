import { Input, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { isFailure, silenceAlertRule } from '../../api/api';
import type { AlertRuleView } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';

export function SilenceDialog(props: {
  rule: AlertRuleView | null;
  report: Reporter;
  onClose: () => void;
  onSaved: () => void;
}) {
  const onFailure = props.report('alerts.silence');
  const [until, setUntil] = useState('');
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    setUntil(
      props.rule?.silentUntilEpochMillis == null
        ? ''
        : new Date(props.rule.silentUntilEpochMillis).toISOString(),
    );
  }, [props.rule]);

  const submit = useCallback(async () => {
    if (props.rule === null) {
      return;
    }
    const trimmed = until.trim();
    const untilMillis = trimmed.length === 0 ? null : new Date(trimmed).getTime();
    // An unparseable date used to become NaN, serialize as null, and silently lift the silence - the exact
    // opposite of what a typo'd extension means. Refuse it instead of guessing.
    if (untilMillis !== null && !Number.isFinite(untilMillis)) {
      onFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'alerts.silenceBadUntil' },
        detail: { key: 'common.noRequestSent' },
      });
      return;
    }
    setBusy(true);
    const answer = await silenceAlertRule(props.rule.id, untilMillis);
    setBusy(false);
    if (isFailure(answer)) {
      onFailure(answer);
      return;
    }
    onFailure(null);
    props.onSaved();
  }, [onFailure, props, until]);

  return (
    <Modal
      title={t('alerts.action.silence')}
      open={props.rule !== null}
      onCancel={props.onClose}
      confirmLoading={busy}
      okText={t('alerts.save')}
      cancelText={t('common.cancel')}
      onOk={() => void submit()}
    >
      <Space orientation="vertical" size={8} style={{ width: '100%' }}>
        <Typography.Text>{t('alerts.silenceHint')}</Typography.Text>
        <Input
          value={until}
          onChange={(event) => setUntil(event.target.value)}
          placeholder="2026-11-17T08:00:00Z"
        />
      </Space>
    </Modal>
  );
}
