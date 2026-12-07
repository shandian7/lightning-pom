import { RobotOutlined, SettingOutlined, MessageOutlined } from '@ant-design/icons';
import { Alert, Flex, Spin, Tabs, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import {
  isFailure,
  readAiConfig,
  type AiConfigSource,
  type AiConfigView,
  type Failure,
} from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useHashRoute } from '../../hooks/useHashRoute';
import { t, type MessageKey } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { AiChat } from './AiChat';
import { AiModels } from './AiModels';

const SOURCE_KEYS: Record<AiConfigSource, MessageKey> = {
  PROVIDER: 'ai.source.PROVIDER',
  LEGACY: 'ai.source.LEGACY',
  DEPLOYMENT: 'ai.source.DEPLOYMENT',
  NONE: 'ai.source.NONE',
};

function sourceDescription(config: AiConfigView): string {
  if (config.source === 'LEGACY') {
    return t('ai.source.legacyOnly');
  }
  if (config.source === 'DEPLOYMENT') {
    return t('ai.source.deployment');
  }
  if (config.source === 'NONE') {
    return t('ai.source.none');
  }
  return config.legacyVariablesPresent ? t('ai.source.legacyPresent') : t('ai.source.providerBody');
}

export function AiScreen(props: { report: Reporter }) {
  const permissions = usePermissions();
  const platformAdmin = permissions.permissions?.platformAdmin === true;
  const canManageTenantModels = permissions.can('MANAGE_TENANT_AI_MODELS');
  const canConfigureModels = platformAdmin || canManageTenantModels;
  const { segments, navigate } = useHashRoute('ai');
  const requestedTab = segments[1] === 'models' ? 'models' : 'chat';
  const tab = requestedTab === 'models' && canConfigureModels ? 'models' : 'chat';

  const reportRef = useRef(props.report);
  reportRef.current = props.report;
  const onReadFailure = useCallback(
    (failure: Failure | null) => reportRef.current('ai-config')(failure),
    [],
  );
  const [config, setConfig] = useState<AiConfigView | null>(null);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [loading, setLoading] = useState(true);

  const reloadConfig = useCallback(async () => {
    setLoading(true);
    const answer = await readAiConfig();
    if (isFailure(answer)) {
      setFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setConfig(answer);
      setFailure(null);
      onReadFailure(null);
    }
    setLoading(false);
  }, [onReadFailure]);

  useEffect(() => {
    void reloadConfig();
  }, [reloadConfig]);

  useEffect(() => {
    if (requestedTab === 'models' && !canConfigureModels) {
      navigate('chat', true);
    }
  }, [canConfigureModels, navigate, requestedTab]);

  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.ai')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('ai.title')}
          </Typography.Title>
        </div>
      </div>

      <InlineFailures failures={[failure]} onRetry={() => void reloadConfig()} />

      {loading && config === null ? (
        <Flex justify="center" className="lp-ai-source-loading">
          <Spin description={t('common.loading')} />
        </Flex>
      ) : config !== null ? (
        <Alert
          className="lp-ai-source"
          type={config.source === 'NONE' ? 'warning' : 'info'}
          showIcon
          title={t('ai.source.banner', { source: t(SOURCE_KEYS[config.source]) })}
          description={
            <Flex vertical gap={4}>
              <span>
                {config.model !== null || config.displayName !== null
                  ? t('ai.source.model', {
                      model: config.displayName ?? config.model ?? '',
                    })
                  : t('ai.source.noModel')}
              </span>
              <span>{sourceDescription(config)}</span>
            </Flex>
          }
        />
      ) : null}

      <Tabs
        className="lp-page-tabs"
        activeKey={tab}
        onChange={(next) => navigate(next === 'models' ? 'models' : 'chat', true)}
        items={[
          {
            key: 'chat',
            label: (
              <span>
                <MessageOutlined /> {t('ai.tabs.chat')}
              </span>
            ),
            children: (
              <AiChat
                report={props.report}
                config={config}
                canConfigureModels={canConfigureModels}
                onOpenModels={() => navigate('models', true)}
              />
            ),
          },
          ...(canConfigureModels
            ? [
                {
                  key: 'models',
                  label: (
                    <span>
                      <SettingOutlined /> {t('ai.tabs.models')}
                    </span>
                  ),
                  children: (
                    <AiModels
                      report={props.report}
                      platformAdmin={platformAdmin}
                      canManageTenantModels={canManageTenantModels}
                      onChanged={reloadConfig}
                    />
                  ),
                },
              ]
            : []),
        ]}
      />
      <span className="lp-visually-hidden">
        <RobotOutlined aria-hidden="true" />
      </span>
    </>
  );
}
