// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { Button, Card, Space, Tabs } from 'antd';
import { useEffect } from 'react';
import { ScreenHead } from '../components/ScreenHead';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { scrollToTop } from '../utils/scroll';
import { CertificateDrawer } from './system/CertificateDrawer';
import { SystemBackupsPane } from './system/SystemBackupsPane';
import { SystemCertificatesPane } from './system/SystemCertificatesPane';
import { GeoDataCard } from './system/GeoDataCard';
import { SystemSettingsPane } from './system/SystemSettingsPane';
import { systemSectionOf } from './system/systemModel';
import { useSystemScreen } from './system/useSystemScreen';

export function SystemScreen() {
  const system = useSystemScreen();
  const { segments, navigate } = useHashRoute('system');
  const tab = systemSectionOf(segments[1]);
  const selectTab = (next: string) => {
    navigate(systemSectionOf(next), true);
    scrollToTop();
  };
  // #/system/mcp and #/system/kb were the old addresses of the two screens that now live under the
  // "AI services" group; a stale bookmark or handover link should land on the new route. replaceState
  // writes no history entry, and the shell learns of it through the dispatched hashchange.
  useEffect(() => {
    const legacy = segments[1] === 'mcp' || segments[1] === 'kb' ? segments[1] : null;
    if (legacy !== null) {
      window.history.replaceState(null, '', `#/${legacy}`);
      window.dispatchEvent(new HashChangeEvent('hashchange'));
    }
  }, [segments]);

  const { loadFailures, load, dismissLoadFailure } = system;

  return (
    <>
      <ScreenHead code="shell.code.system" title="nav.system" />
      <Card
        title={
          <Space>
            <SafetyCertificateOutlined />
            {t('system.title')}
          </Space>
        }
        extra={
          <Button icon={<ReloadOutlined />} onClick={() => void load()}>
            {t('common.refresh')}
          </Button>
        }
      >
        <Tabs
          activeKey={tab}
          onChange={selectTab}
          items={[
            {
              key: 'backups',
              label: t('system.tab.backups'),
              children: (
                <SystemBackupsPane
                  backups={system.backups}
                  failure={loadFailures.backups}
                  busy={system.busy}
                  onDismissFailure={() => dismissLoadFailure('backups')}
                  onRetry={() => void load()}
                  onCreate={() => void system.create()}
                  onRestore={(row) => void system.restore(row)}
                  onDelete={(row) => void system.backup(row)}
                />
              ),
            },
            {
              key: 'certificates',
              label: t('system.tab.certificates'),
              children: (
                <SystemCertificatesPane
                  certificates={system.certificates}
                  failure={loadFailures.certificates}
                  busy={system.busy}
                  onDismissFailure={() => dismissLoadFailure('certificates')}
                  onRetry={() => void load()}
                  onAdd={() => system.setCertOpen(true)}
                  onRemove={(row) => void system.removeCert(row)}
                />
              ),
            },
            {
              key: 'settings',
              label: t('system.tab.settings'),
              // The settings form owns a useForm instance created at the screen's top level; without
              // forceRender the pane only mounts when first opened and the instance reads as unconnected.
              forceRender: true,
              children: (
                <>
                  <SystemSettingsPane
                    info={system.info}
                    config={system.config}
                    form={system.configForm}
                    failure={loadFailures.info ?? loadFailures.config}
                    busy={system.busy}
                    onDismissFailure={() =>
                      dismissLoadFailure(loadFailures.info ? 'info' : 'config')
                    }
                    onRetry={() => void load()}
                    onSave={() => void system.saveConfig()}
                  />
                  <GeoDataCard />
                </>
              ),
            },
          ]}
        />
      </Card>

      <CertificateDrawer
        open={system.certOpen}
        form={system.certForm}
        busy={system.busy}
        onClose={() => system.setCertOpen(false)}
        onSave={() => void system.cert()}
      />
    </>
  );
}
