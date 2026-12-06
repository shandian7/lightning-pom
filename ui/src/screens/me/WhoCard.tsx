import { Button, Card, Descriptions, Divider, Space, Tag, Typography } from 'antd';
import { useEffect, useState } from 'react';
import { readOwnEvents, type Failure, type OwnTrail, type Principal } from '../../api/api';
import { t } from '../../i18n/i18n';
import { OwnTrailList } from './OwnTrailList';

export function WhoCard(props: { who: Principal; onSignOut: () => void }) {
  const [trail, setTrail] = useState<OwnTrail | Failure | null>(null);

  // Once per card, same bargain as the rotate card: the trail is a fact about the chain, not about the form.
  useEffect(() => {
    let live = true;
    readOwnEvents().then((answer) => {
      if (live) {
        setTrail(answer);
      }
    });
    return () => {
      live = false;
    };
  }, []);

  return (
    <Card
      title={t('who.title')}
      extra={
        <Button size="small" onClick={props.onSignOut}>
          {t('who.signOut')}
        </Button>
      }
    >
      <Descriptions column={1} size="small">
        <Descriptions.Item label={t('who.operator')}>
          {props.who.displayName?.trim() || props.who.id}
        </Descriptions.Item>
        <Descriptions.Item label={t('who.tenant')}>{props.who.tenant}</Descriptions.Item>
        <Descriptions.Item label={t('who.roles')}>
          <Space size={4} wrap>
            {props.who.roles.map((role) => (
              <Tag key={role} variant="filled">
                {role}
              </Tag>
            ))}
          </Space>
        </Descriptions.Item>
      </Descriptions>
      <Typography.Paragraph
        type="secondary"
        style={{ marginTop: 'var(--lp-space-3)', marginBottom: 'var(--lp-space-0)' }}
      >
        {t('who.explainer')}
      </Typography.Paragraph>
      <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
      <OwnTrailList reading={trail} />
    </Card>
  );
}
