// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Tag } from 'antd';
import type { ReactNode } from 'react';
import { zh } from '../i18n/catalog';
import { t, type MessageKey } from '../i18n/i18n';

/**
 * Enum values arrive as backend keys (`RUNNING`, `identity.login`). A domain that has a translation
 * reads in the operator's language; one that does not yet falls back to the value itself rather than
 * to a blank cell. The fallback is deliberately visible in review: adding the domain's catalog keys is
 * the fix, not hiding the key behind a dash.
 */
export function enumLabel(domain: string, value: string): string {
  const key = `enum.${domain}.${value}`;
  if (!Object.hasOwn(zh, key)) {
    return value;
  }
  return t(key as MessageKey);
}

export function EnumTag(props: { domain: string; value: string; color?: string }): ReactNode {
  return (
    <Tag {...(props.color === undefined ? {} : { color: props.color })}>
      {enumLabel(props.domain, props.value)}
    </Tag>
  );
}
