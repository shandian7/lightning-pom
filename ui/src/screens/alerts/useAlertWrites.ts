// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useCallback, useState } from 'react';
import {
  deleteAlertChannel,
  deleteAlertRule,
  isFailure,
  previewAlertRule,
  resendAlertDelivery,
  testAlertChannel,
  type AlertChannelView,
  type AlertDeliveryView,
  type AlertRuleView,
  type Failure,
} from '../../api/api';
import { t } from '../../i18n/i18n';
import type { RulePreview } from './PreviewModal';

/**
 * The alert screen's write and preview actions plus their one shared busy flag. Preview is a read that
 * opens a modal; sharing the busy flag keeps two actions from interleaving their failure alerts and
 * modal state. Each action reloads only the tab it changed.
 */
export function useAlertWrites(options: {
  onWriteFailure: (failure: Failure | null) => void;
  notify: (title: string, content: string) => void;
  reloadRules: () => void;
  reloadChannels: () => void;
  reloadDeliveries: () => void;
}) {
  const { onWriteFailure, notify, reloadRules, reloadChannels, reloadDeliveries } = options;
  const [busy, setBusy] = useState(false);
  const [preview, setPreview] = useState<RulePreview | null>(null);

  const removeRule = useCallback(
    async (rule: AlertRuleView) => {
      setBusy(true);
      try {
        const answer = await deleteAlertRule(rule.id);
        if (answer !== true) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        reloadRules();
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure, reloadRules],
  );

  const removeChannel = useCallback(
    async (channel: AlertChannelView) => {
      setBusy(true);
      try {
        const answer = await deleteAlertChannel(channel.id);
        if (answer !== true) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        reloadChannels();
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure, reloadChannels],
  );

  const testChannel = useCallback(
    async (channel: AlertChannelView) => {
      setBusy(true);
      try {
        const answer = await testAlertChannel(channel.id);
        if (isFailure(answer)) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        notify(t('alerts.testResult'), answer.sent ? t('alerts.testSent') : answer.detail);
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure, notify],
  );

  const resend = useCallback(
    async (delivery: AlertDeliveryView) => {
      setBusy(true);
      try {
        const answer = await resendAlertDelivery(delivery.id);
        if (isFailure(answer)) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        reloadDeliveries();
      } finally {
        setBusy(false);
      }
    },
    [onWriteFailure, reloadDeliveries],
  );

  const runPreview = useCallback(
    async (rule: AlertRuleView) => {
      if (busy) {
        return;
      }
      setBusy(true);
      try {
        const answer = await previewAlertRule(rule.id);
        if (isFailure(answer)) {
          onWriteFailure(answer);
          return;
        }
        onWriteFailure(null);
        setPreview({
          rule,
          complete: answer.complete,
          candidates: answer.candidates as Record<string, unknown>[],
        });
      } finally {
        setBusy(false);
      }
    },
    [busy, onWriteFailure],
  );

  return { busy, preview, setPreview, removeRule, removeChannel, testChannel, resend, runPreview };
}
