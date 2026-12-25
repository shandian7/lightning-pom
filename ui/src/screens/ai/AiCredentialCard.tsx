// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Card, Flex, Input, Popconfirm, Space, Typography } from 'antd';
import {
  deleteAiCredential,
  type AiCheckView,
  type AiProviderView,
  type Failure,
} from '../../api/api';
import { t } from '../../i18n/i18n';

/** The provider credential card: API key entry, save/test and the saved test answer. */
export function AiCredentialCard(props: {
  selected: AiProviderView;
  canManageTenantModels: boolean;
  credentialKey: string;
  check: AiCheckView | null;
  busy: string | null;
  onCredentialKeyChange: (value: string) => void;
  onSaveCredential: () => Promise<void>;
  onTestCredential: () => Promise<void>;
  runWrite: (key: string, action: () => Promise<unknown | Failure>) => Promise<boolean>;
}) {
  const {
    selected,
    canManageTenantModels,
    credentialKey,
    check,
    busy,
    onCredentialKeyChange,
    onSaveCredential,
    onTestCredential,
    runWrite,
  } = props;
  return (
    <Card size="small" title={t('ai.models.credential')}>
      {!canManageTenantModels ? (
        <Typography.Paragraph type="secondary">
          {t('ai.models.credentialOwnerOnly')}
        </Typography.Paragraph>
      ) : null}
      <Flex vertical gap={4}>
        <Typography.Text type="secondary">{t('ai.models.baseUrl')}</Typography.Text>
        <Typography.Text code aria-label={t('ai.models.baseUrl')}>
          {selected.baseUrl}
        </Typography.Text>
      </Flex>
      <Typography.Paragraph type="secondary">
        {selected.hasCredential ? t('ai.models.hasKeyShort') : t('ai.models.noKey')}
      </Typography.Paragraph>
      {canManageTenantModels ? (
        <Flex vertical gap={8}>
          <Input.Password
            name={`ai-key-${selected.id}`}
            // Chrome's password manager treats this as the login form's password field
            // and then fills the nearest visible text box with the site credential;
            // new-password is the one attribute it never back-fills.
            autoComplete="new-password"
            aria-label={t('ai.models.apiKey')}
            value={credentialKey}
            onChange={(event) => onCredentialKeyChange(event.target.value)}
            placeholder={t('ai.models.apiKeyPlaceholder')}
          />
          <Typography.Text type="secondary">{t('ai.models.apiKeyUnsavedTest')}</Typography.Text>
          <Space wrap>
            <Button
              type="primary"
              loading={busy === `credential:${selected.id}`}
              onClick={() => void onSaveCredential()}
            >
              {t('ai.models.saveKey')}
            </Button>
            <Button loading={busy === 'check'} onClick={() => void onTestCredential()}>
              {busy === 'check' ? t('ai.models.testing') : t('ai.models.test')}
            </Button>
            {selected.hasCredential ? (
              <Popconfirm
                title={t('ai.models.clearKeyTitle')}
                description={t('ai.models.clearKeyBody')}
                okText={t('ai.models.clearKey')}
                cancelText={t('common.rethink')}
                onConfirm={() =>
                  void runWrite(`credential-delete:${selected.id}`, () =>
                    deleteAiCredential(selected.id),
                  )
                }
              >
                <Button danger>{t('ai.models.clearKey')}</Button>
              </Popconfirm>
            ) : null}
          </Space>
        </Flex>
      ) : null}
      {check !== null ? (
        <Alert
          className="lp-ai-check-result"
          type={check.ok ? 'success' : 'warning'}
          showIcon
          title={
            check.ok
              ? t('ai.models.testOk', { model: check.model ?? '' })
              : t('ai.models.testFailed', {
                  category: t(`ai.check.category.${check.category}`),
                  detail: check.detail,
                })
          }
          description={
            check.ok && check.detail ? (
              <span>{t('ai.models.testDetail', { detail: check.detail })}</span>
            ) : undefined
          }
        />
      ) : null}
    </Card>
  );
}
