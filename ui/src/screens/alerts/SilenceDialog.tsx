// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Modal, Space, Typography } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { isFailure, silenceAlertRule, unreachableFailure } from '../../api/api';
import type { AlertRuleView } from '../../api/api';
import { useReporter } from '../../components/FailureReporter';
import { LocalWriteFailure, useLocalWriteFailure } from '../../components/LocalWriteFailure';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';

export function SilenceDialog(props: {
  rule: AlertRuleView | null;
  onClose: () => void;
  onSaved: () => void;
}) {
  const writeFailure = useLocalWriteFailure(useReporter(), 'alerts.silence');
  const [until, setUntil] = useState('');
  const [busy, setBusy] = useState(false);
  const storedUntil =
    props.rule?.silentUntilEpochMillis == null
      ? ''
      : new Date(props.rule.silentUntilEpochMillis).toISOString();
  const dirty = props.rule !== null && until !== storedUntil;
  const requestClose = useDirtyClose(dirty, props.onClose);

  useEffect(() => {
    setUntil(storedUntil);
    if (props.rule !== null) {
      writeFailure.clear();
    }
    // storedUntil derives from the rule; depending on the rule keeps reopening the same row a reset.
  }, [props.rule, storedUntil, writeFailure.clear]);

  const submit = useCallback(async () => {
    if (props.rule === null) {
      return;
    }
    const trimmed = until.trim();
    const untilMillis = trimmed.length === 0 ? null : new Date(trimmed).getTime();
    // An unparseable date used to become NaN, serialize as null, and silently lift the silence - the exact
    // opposite of what a typo'd extension means. Refuse it instead of guessing.
    if (untilMillis !== null && !Number.isFinite(untilMillis)) {
      writeFailure.note({
        kind: 'unknown',
        code: null,
        message: { key: 'alerts.silenceBadUntil' },
        detail: { key: 'common.noRequestSent' },
      });
      return;
    }
    setBusy(true);
    try {
      const answer = await silenceAlertRule(props.rule.id, untilMillis);
      if (isFailure(answer)) {
        writeFailure.note(answer);
        return;
      }
      writeFailure.note(null);
      props.onSaved();
    } catch (cause) {
      writeFailure.note(unreachableFailure(cause));
    } finally {
      setBusy(false);
    }
  }, [props, until, writeFailure.note]);

  return (
    <Modal
      title={t('alerts.action.silence')}
      open={props.rule !== null}
      onCancel={requestClose}
      confirmLoading={busy}
      okText={t('alerts.save')}
      cancelText={t('common.cancel')}
      onOk={() => void submit()}
    >
      <LocalWriteFailure failure={writeFailure.failure} onClose={writeFailure.clear} />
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
