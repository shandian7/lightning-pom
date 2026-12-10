import { ApiOutlined, SafetyCertificateOutlined } from '@ant-design/icons';
import { Tabs, Typography } from 'antd';
import { useCallback, useEffect } from 'react';
import type { Reporter } from '../components/FailureAlert';
import { useHashRoute } from '../hooks/useHashRoute';
import { t } from '../i18n/i18n';
import { usePermissions } from '../permissions/PermissionProvider';
import { McpClientsCard } from './system/McpClientsCard';
import { McpServersCard } from './system/McpServersCard';

type McpTab = 'servers' | 'clients';

/**
 * MCP has two independently governed halves: remote servers and the inbound credentials issued to MCP
 * clients. Tab visibility is UX only; every management endpoint remains authorized server-side.
 */
export function McpScreen(props: { report: Reporter }) {
  const permissions = usePermissions();
  const platformAdmin = permissions.permissions?.platformAdmin === true;
  const canManageServers = platformAdmin || permissions.can('MANAGE_MCP_SERVERS');
  const canManageClients = platformAdmin || permissions.can('MANAGE_MCP_CLIENTS');
  const { segments, navigate } = useHashRoute('mcp');
  const requested = segments[1] === 'clients' ? 'clients' : 'servers';
  const tab: McpTab = requested === 'clients' ? 'clients' : 'servers';
  const allowed = tab === 'clients' ? canManageClients : canManageServers;

  useEffect(() => {
    if (!permissions.loaded) return;
    if (!allowed) {
      if (tab === 'clients' && canManageServers) {
        navigate('servers', true);
      } else if (tab === 'servers' && canManageClients) {
        navigate('clients', true);
      }
    }
  }, [allowed, canManageClients, canManageServers, navigate, permissions.loaded, tab]);

  const onChange = useCallback(
    (next: string) => navigate(next === 'clients' ? 'clients' : 'servers', true),
    [navigate],
  );

  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.mcp')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('nav.mcp')}
          </Typography.Title>
        </div>
      </div>
      <Tabs
        className="lp-page-tabs"
        activeKey={tab}
        onChange={onChange}
        items={[
          ...(canManageServers
            ? [
                {
                  key: 'servers',
                  label: (
                    <span>
                      <ApiOutlined aria-hidden="true" /> {t('mcp.tabs.servers')}
                    </span>
                  ),
                  children: <McpServersCard report={props.report} />,
                },
              ]
            : []),
          ...(canManageClients
            ? [
                {
                  key: 'clients',
                  label: (
                    <span>
                      <SafetyCertificateOutlined aria-hidden="true" /> {t('mcp.tabs.clients')}
                    </span>
                  ),
                  children: <McpClientsCard report={props.report} />,
                },
              ]
            : []),
        ]}
      />
    </>
  );
}
