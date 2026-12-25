// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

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
      <Descriptions
        column={1}
        size="small"
        items={[
          {
            label: t('who.operator'),
            children: props.who.displayName?.trim() || props.who.id,
          },
          { label: t('who.tenant'), children: props.who.tenant },
          {
            label: t('who.roles'),
            children: (
              <Space size={4} wrap>
                {props.who.roles.map((role) => (
                  <Tag key={role} variant="filled">
                    {role}
                  </Tag>
                ))}
              </Space>
            ),
          },
        ]}
      />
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
