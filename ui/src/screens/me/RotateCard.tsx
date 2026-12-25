// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Card, Divider, Form, Input, Tag, Typography } from 'antd';
import { useEffect, useState } from 'react';
import { MIN_PASSWORD_LENGTH, readOwnEvents, type Failure, type OwnTrail } from '../../api/api';
import { t } from '../../i18n/i18n';
import { WhoMovedIt } from './WhoMovedIt';

export function RotateCard(props: {
  busy: boolean;
  why: 'owed' | 'refused';
  onRotate: (values: { current: string; next: string }) => void;
}) {
  const [trail, setTrail] = useState<OwnTrail | Failure | null>(null);

  // Once per card: the answer is a fact about the chain, and the chain does not move while the form is being
  // filled. The flag is for the case the browser remembers for you - a rotate that succeeds unmounts this card
  // while the read is still in flight, and writing into unmounted state is a warning nobody reads.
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
      title={t('rotate.title')}
      extra={<Tag color="orange">{t('account.owingPasswordChange')}</Tag>}
    >
      <Typography.Paragraph type="secondary">
        {props.why === 'refused' ? t('rotate.explainerRefused') : t('rotate.explainer')}
      </Typography.Paragraph>
      <WhoMovedIt reading={trail} />
      <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
      <Form layout="vertical" onFinish={props.onRotate} disabled={props.busy}>
        <Form.Item
          name="current"
          label={t('rotate.current')}
          rules={[{ required: true, message: t('rotate.needCurrent') }]}
        >
          <Input.Password autoComplete="current-password" />
        </Form.Item>
        <Form.Item
          name="next"
          label={t('rotate.next')}
          rules={[
            { required: true, message: t('rotate.needNext') },
            {
              min: MIN_PASSWORD_LENGTH,
              message: t('org.password.tooShort', { min: MIN_PASSWORD_LENGTH }),
            },
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" block loading={props.busy}>
            {t('rotate.submit')}
          </Button>
        </Form.Item>
      </Form>
    </Card>
  );
}
