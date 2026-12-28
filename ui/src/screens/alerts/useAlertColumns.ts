// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useMemo } from 'react';
import type { AlertChannelView, AlertDeliveryView, AlertRuleView } from '../../api/api';
import {
  alertChannelColumns,
  alertDeliveryColumns,
  alertEventColumns,
  alertRuleColumns,
} from './columns';

/** The four tab column builders, wired to the screen's permissions, busy flag and row actions. */
export function useAlertColumns(options: {
  canWriteRules: boolean;
  canWriteChannels: boolean;
  busy: boolean;
  runPreview: (rule: AlertRuleView) => Promise<void>;
  editRule: (rule: AlertRuleView) => void;
  silenceRule: (rule: AlertRuleView) => void;
  removeRule: (rule: AlertRuleView) => Promise<void>;
  testChannel: (channel: AlertChannelView) => Promise<void>;
  editChannel: (channel: AlertChannelView) => void;
  removeChannel: (channel: AlertChannelView) => Promise<void>;
  resend: (delivery: AlertDeliveryView) => Promise<void>;
}) {
  const {
    canWriteRules,
    canWriteChannels,
    busy,
    runPreview,
    editRule,
    silenceRule,
    removeRule,
    testChannel,
    editChannel,
    removeChannel,
    resend,
  } = options;

  const ruleColumns = useMemo(
    () =>
      alertRuleColumns({
        canWriteRules,
        busy,
        runPreview: (row) => void runPreview(row),
        editRule,
        silenceRule,
        removeRule: (row) => void removeRule(row),
      }),
    [busy, canWriteRules, removeRule, runPreview, editRule, silenceRule],
  );

  const channelColumns = useMemo(
    () =>
      alertChannelColumns({
        canWriteChannels,
        busy,
        testChannel: (row) => void testChannel(row),
        editChannel,
        removeChannel: (row) => void removeChannel(row),
      }),
    [busy, canWriteChannels, removeChannel, testChannel, editChannel],
  );

  const eventColumns = useMemo(() => alertEventColumns(), []);

  const deliveryColumns = useMemo(
    () =>
      alertDeliveryColumns({
        canWriteRules,
        busy,
        resend: (row) => void resend(row),
      }),
    [busy, canWriteRules, resend],
  );

  return { ruleColumns, channelColumns, eventColumns, deliveryColumns };
}
