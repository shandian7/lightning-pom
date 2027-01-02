// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { AlertChannelView } from '../../api/api';

export type ChannelValues = {
  name: string;
  kind: 'EMAIL' | 'WEBHOOK';
  provider: 'GENERIC' | 'DINGTALK' | 'WECOM' | 'FEISHU';
  enabled: boolean;
  emailHost: string;
  emailPort: number;
  emailUsername: string;
  emailPassword: string;
  emailFrom: string;
  emailFromName: string;
  emailTo: string;
  emailSecurity: string;
  webhookUrl: string;
  signingSecret: string;
};

export function defaultValues(): ChannelValues {
  return {
    name: '',
    kind: 'WEBHOOK',
    provider: 'GENERIC',
    enabled: true,
    emailHost: '',
    emailPort: 587,
    emailUsername: '',
    emailPassword: '',
    emailFrom: '',
    emailFromName: '',
    emailTo: '',
    emailSecurity: 'STARTTLS',
    webhookUrl: '',
    signingSecret: '',
  };
}

export function storedValues(channel: AlertChannelView): ChannelValues {
  return {
    ...defaultValues(),
    name: channel.name,
    kind: channel.kind,
    provider: channel.provider ?? 'GENERIC',
    enabled: channel.enabled,
  };
}

/** The active channel shape is what the write sends; the other shape's hidden inputs are irrelevant. */
/** Optional write patch: an untouched field is explicitly allowed to be `undefined`. */
export type ChannelPatch = { [K in keyof ChannelValues]?: ChannelValues[K] | undefined };

export function submittedValues(values: Partial<ChannelValues> | undefined): ChannelPatch {
  const common: ChannelPatch = {
    name: values?.name,
    kind: values?.kind,
    enabled: values?.enabled,
  };
  if (values?.kind === 'EMAIL') {
    return {
      ...common,
      emailHost: values.emailHost,
      emailPort: values.emailPort,
      emailUsername: values.emailUsername,
      emailPassword: values.emailPassword,
      emailFrom: values.emailFrom,
      emailFromName: values.emailFromName,
      emailTo: values.emailTo,
      emailSecurity: values.emailSecurity,
    };
  }
  return {
    ...common,
    provider: values?.provider,
    webhookUrl: values?.webhookUrl,
    signingSecret: values?.signingSecret,
  };
}
