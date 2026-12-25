// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import type { FormInstance } from 'antd';
import { useEffect, useRef, useState } from 'react';
import { useDirtyClose } from '../../hooks/useDirtyClose';

/**
 * The shared dirty-tracking state of the alert editors: a draft snapshot of the form, reset when the drawer
 * opens or the edited row changes, and a close request that asks before discarding edits.
 */
export function useEditorDraft<T extends object>(options: {
  form: FormInstance<T>;
  open: boolean;
  editing: unknown;
  buildInitial: () => T;
  submitted: (values: Partial<T> | undefined) => unknown;
  clearFailure: () => void;
  onClose: () => void;
}) {
  const { form, open, editing } = options;
  const latest = useRef(options);
  latest.current = options;
  const [draft, setDraft] = useState<Partial<T> | null>(null);
  const initial = options.buildInitial();
  const dirty =
    open &&
    draft !== null &&
    JSON.stringify(options.submitted(draft)) !== JSON.stringify(options.submitted(initial));
  const requestClose = useDirtyClose(dirty, options.onClose);

  useEffect(() => {
    if (!open) {
      setDraft(null);
      return;
    }
    const current = latest.current;
    current.form.resetFields();
    current.form.setFieldsValue(current.buildInitial());
    current.clearFailure();
    setDraft(current.form.getFieldsValue(true));
  }, [form, open, editing]);

  return { draft, setDraft, requestClose };
}
