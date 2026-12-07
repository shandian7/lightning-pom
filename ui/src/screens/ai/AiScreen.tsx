import { RobotOutlined, SettingOutlined, MessageOutlined } from '@ant-design/icons';
import { Tabs, Typography } from 'antd';
import { useCallback, useEffect, useRef, useState } from 'react';
import { isFailure, readAiConfig, type AiConfigView, type Failure } from '../../api/api';
import type { Reporter } from '../../components/FailureAlert';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import { useHashRoute } from '../../hooks/useHashRoute';
import { t } from '../../i18n/i18n';
import { usePermissions } from '../../permissions/PermissionProvider';
import { AiChat } from './AiChat';
import { AiModels } from './AiModels';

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

  const reloadConfig = useCallback(async () => {
    const answer = await readAiConfig();
    if (isFailure(answer)) {
      setFailure(answer);
      onReadFailure(escalatedFailure([answer]));
    } else {
      setConfig(answer);
      setFailure(null);
      onReadFailure(null);
    }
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
