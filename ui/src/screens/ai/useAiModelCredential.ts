// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect, useState } from 'react';
import {
  checkAiProvider,
  isFailure,
  putAiCredential,
  type AiCheckView,
  type AiProviderView,
  type Failure,
} from '../../api/api';
import { t } from '../../i18n/i18n';

/** The provider credential field, its remember/leave-unchanged rules and the connection check. */
export function useAiModelCredential(options: {
  selectedId: string | null;
  selected: AiProviderView | null;
  runWrite: (key: string, action: () => Promise<unknown>) => Promise<boolean>;
  onWriteFailure: (failure: Failure | null) => void;
  setWriteFailure: (failure: Failure | null) => void;
  setBusy: (busy: string | null) => void;
  setNotice: (notice: string) => void;
}) {
  const { selectedId, selected, runWrite, onWriteFailure, setWriteFailure, setBusy, setNotice } =
    options;
  const [credentialKey, setCredentialKey] = useState('');
  const [check, setCheck] = useState<AiCheckView | null>(null);

  useEffect(() => {
    setCheck(null);
    setCredentialKey('');
  }, [selectedId]);

  const saveCredential = async () => {
    if (selected === null) {
      return;
    }
    if (credentialKey.trim() === '') {
      if (selected.hasCredential) {
        setNotice(t('ai.models.apiKeyUnchanged'));
        return;
      }
      setWriteFailure({
        kind: 'unknown',
        code: null,
        message: { key: 'ai.models.apiKeyNeed' },
      });
      return;
    }
    const saved = await runWrite(`credential:${selected.id}`, () =>
      putAiCredential(selected.id, credentialKey),
    );
    if (saved) {
      setCredentialKey('');
    }
  };

  const testCredential = async () => {
    if (selected === null) {
      return;
    }
    setBusy('check');
    setWriteFailure(null);
    const answer = await checkAiProvider(
      selected.id,
      credentialKey.trim() === '' ? undefined : credentialKey,
    );
    setBusy(null);
    if (isFailure(answer)) {
      setWriteFailure(answer);
      onWriteFailure(answer);
      return;
    }
    onWriteFailure(null);
    setCheck(answer);
  };

  return { credentialKey, setCredentialKey, check, saveCredential, testCredential };
}
