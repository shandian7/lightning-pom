import { Card, Typography } from 'antd';
import type { Reporter } from '../components/FailureAlert';
import { t } from '../i18n/i18n';
import { RegistriesPane } from './registries/RegistriesPane';

/**
 * The tenant's private registry credentials as their own object.
 *
 * <p>Registries were a tab inside one machine's Docker card, which put a tenant-wide credential behind a
 * machine you happened to open. The credential is shared by every machine in the tenant, so the page is the
 * honest home: the object is the tenant's registry list, not one machine's.
 */
export function RegistriesScreen(props: { report: Reporter }) {
  return (
    <>
      <div className="lp-page-head">
        <div>
          <span className="lp-page-code">{t('shell.code.registries')}</span>
          <Typography.Title level={2} className="lp-page-title">
            {t('nav.registries')}
          </Typography.Title>
        </div>
      </div>
      <Card title={t('nav.registries')}>
        <RegistriesPane report={props.report} />
      </Card>
    </>
  );
}
