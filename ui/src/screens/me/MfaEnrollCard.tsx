import { SafetyOutlined } from '@ant-design/icons';
import { Card, Space, Typography } from 'antd';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { MfaEnrollmentPanel } from './MfaEnrollmentPanel';

/**
 * The screen a session is confined to when its roles require a factor it does not have. It is a full card rather
 * than the normal console because every work route answers 403 until the code is confirmed.
 */
export function MfaEnrollCard(props: { report: Reporter; onEnrolled: () => Promise<void> }) {
  return (
    <Card
      title={
        <Space size={8}>
          <SafetyOutlined />
          {t('mfa.mustEnrollTitle')}
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">{t('mfa.mustEnrollBody')}</Typography.Paragraph>
      <MfaEnrollmentPanel report={props.report} onEnrolled={props.onEnrolled} />
    </Card>
  );
}
