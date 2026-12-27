// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Input, Typography } from 'antd';
import { useMemo, useState } from 'react';
import { t } from '../../../i18n/i18n';

export function JsonMapInput(props: {
  label: string;
  value?: Record<string, string> | undefined;
  onChange: (value: Record<string, string>) => void;
}) {
  const incoming = useMemo(() => JSON.stringify(props.value ?? {}), [props.value]);
  const [text, setText] = useState(() => JSON.stringify(props.value ?? {}, null, 2));
  const [source, setSource] = useState(incoming);
  const [invalid, setInvalid] = useState(false);
  if (incoming !== source) {
    setSource(incoming);
    setText(JSON.stringify(props.value ?? {}, null, 2));
    setInvalid(false);
  }
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        {...(invalid ? { status: 'error' as const } : {})}
        value={text}
        onChange={(event) => {
          const raw = event.target.value;
          setText(raw);
          try {
            const value = JSON.parse(raw) as unknown;
            if (value && typeof value === 'object' && !Array.isArray(value)) {
              const record = value as Record<string, string>;
              setSource(JSON.stringify(record));
              props.onChange(record);
              setInvalid(false);
              return;
            }
            throw new Error('not an object');
          } catch {
            // A JSON object is the only shape this field can hold; say so here rather than at save time.
            setInvalid(true);
          }
        }}
      />
      {invalid ? (
        <Typography.Text type="danger">{t('pipelines.orchestration.invalidJson')}</Typography.Text>
      ) : null}
    </>
  );
}

export function JsonInput(props: {
  label: string;
  value: unknown;
  onChange: (value: unknown) => void;
}) {
  const incoming = useMemo(() => JSON.stringify(props.value ?? null), [props.value]);
  const [text, setText] = useState(() => JSON.stringify(props.value ?? null, null, 2));
  const [source, setSource] = useState(incoming);
  const [invalid, setInvalid] = useState(false);
  if (incoming !== source) {
    setSource(incoming);
    setText(JSON.stringify(props.value ?? null, null, 2));
    setInvalid(false);
  }
  return (
    <>
      <Typography.Text>{props.label}</Typography.Text>
      <Input.TextArea
        aria-label={props.label}
        value={text}
        {...(invalid ? { status: 'error' as const } : {})}
        onChange={(event) => {
          const raw = event.target.value;
          setText(raw);
          try {
            const value = JSON.parse(raw) as unknown;
            setSource(JSON.stringify(value));
            props.onChange(value);
            setInvalid(false);
          } catch {
            setInvalid(true);
          }
        }}
      />
      {invalid ? (
        <Typography.Text type="danger">{t('pipelines.orchestration.invalidJson')}</Typography.Text>
      ) : null}
    </>
  );
}
