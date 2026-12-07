import { Typography } from 'antd';
import type { Reporter } from '../components/FailureAlert';
import { t } from '../i18n/i18n';
import { McpClientsCard } from './system/McpClientsCard';

/**
 * The MCP client roster as its own screen. It used to be a section of the system tab; the console's
 * navigation now groups it with AI under "AI services", so the platform administration surface and
 * the AI surface each read as one place.
 */
export function McpScreen(props: { report: Reporter }) {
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
      <McpClientsCard report={props.report} />
    </>
  );
}
