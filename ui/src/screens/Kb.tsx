import { Typography } from 'antd';
import type { Reporter } from '../components/FailureAlert';
import { t } from '../i18n/i18n';
import { KnowledgeCard } from './system/KnowledgeCard';

/**
 * The knowledge base as its own screen. It used to be a section of the system tab; the console's
 * navigation now groups it with AI under "AI services", so ingestion and retrieval read as one place.
 */
export function KbScreen(props: { report: Reporter }) {
  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.kb')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('nav.kb')}
          </Typography.Title>
        </div>
      </div>
      <KnowledgeCard report={props.report} />
    </>
  );
}
