// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Select } from 'antd';
import type { ReactNode } from 'react';

/**
 * A multiple select inside a form item: the item injects its own `value`/`onChange`, so the wrapper
 * forwards those and then reports the change upward. Replacing the injected handler outright would leave
 * the form field out of step with what the operator picked.
 */
export function MenusGate(props: {
  value?: string[];
  onChange?: (value: string[]) => void;
  options: { label: ReactNode; options: { value: string; label: string }[] }[];
  onPicked: (value: string[]) => void;
  ariaLabel: string;
}) {
  return (
    <Select
      aria-label={props.ariaLabel}
      mode="multiple"
      allowClear
      options={props.options}
      optionFilterProp="label"
      {...(props.value === undefined ? {} : { value: props.value })}
      onChange={(next) => {
        props.onChange?.(next as string[]);
        props.onPicked(next as string[]);
      }}
    />
  );
}

/**
 * The actions multi-select, which additionally reports what the operator explicitly picked, keeping a
 * hand-toggled action from being dropped when the menus change underneath it.
 */
export function ActionsGate(props: {
  value?: string[];
  onChange?: (value: string[]) => void;
  options: { value: string; label: string }[];
  onPick: (picked: Set<string>) => void;
  ariaLabel: string;
}) {
  return (
    <Select
      aria-label={props.ariaLabel}
      mode="multiple"
      allowClear
      options={props.options}
      optionFilterProp="label"
      {...(props.value === undefined ? {} : { value: props.value })}
      onChange={(next) => {
        const picked = new Set(next as string[]);
        props.onChange?.(next as string[]);
        props.onPick(picked);
      }}
    />
  );
}
