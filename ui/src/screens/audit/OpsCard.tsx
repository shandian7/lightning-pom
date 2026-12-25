// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ReloadOutlined } from '@ant-design/icons';
import { Button, Card, Empty, Form, InputNumber, Segmented, Space, Spin } from 'antd';
import { useCallback, useEffect, useState } from 'react';
import { isFailure, readOpsSummary, readOpsWatch } from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { useReport } from '../../components/FailureReporter';
import { escalatedFailure } from '../../components/failurePolicy';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';
import { OpsReadingPanel, type OpsReading } from './OpsReadingPanel';

type OpsView = 'summary' | 'watch';

type OpsFormValues = {
  staleMinutes?: number;
  stalledMax?: number;
  cancelRequestedMax?: number;
};

export function OpsCard() {
  const onFailure = useReport('ops');
  const [view, setView] = useState<OpsView>('summary');
  const [reading, setReading] = useState<OpsReading | null>(null);
  const [readFailure, setReadFailure] = useReadFailure();
  const [loading, setLoading] = useState(false);
  const [form] = Form.useForm<OpsFormValues>();

  // Read on submit only, never on each keystroke: two of these three fields change whether the page judges at
  // all, so a request per character would also be a different answer per character.
  const load = useCallback(
    async (values: OpsFormValues, nextView: OpsView) => {
      setLoading(true);
      const staleMinutes = values.staleMinutes ?? 15;
      if (nextView === 'summary') {
        const answer = await readOpsSummary(
          staleMinutes,
          values.stalledMax,
          values.cancelRequestedMax,
        );
        if (isFailure(answer)) {
          setReadFailure(answer);
          onFailure(escalatedFailure([answer]));
          setReading((current) => (current?.view === nextView ? current : null));
        } else {
          setReadFailure(null);
          onFailure(null);
          setReading({ view: 'summary', data: answer });
        }
      } else {
        const answer = await readOpsWatch(
          staleMinutes,
          values.stalledMax,
          values.cancelRequestedMax,
        );
        if (isFailure(answer)) {
          setReadFailure(answer);
          onFailure(escalatedFailure([answer]));
          setReading((current) => (current?.view === nextView ? current : null));
        } else {
          setReadFailure(null);
          onFailure(null);
          setReading({ view: 'watch', data: answer });
        }
      }
      setLoading(false);
    },
    [onFailure, setReadFailure],
  );

  useEffect(() => {
    void load({}, 'summary');
  }, [load]);

  const switchView = (next: OpsView) => {
    setView(next);
    void load(form.getFieldsValue(), next);
  };

  return (
    <Card
      title={t('ops.title')}
      extra={
        <Space size={8}>
          <Segmented
            size="small"
            value={view}
            onChange={(value) => switchView(value as OpsView)}
            options={[
              { label: t('ops.mode.summary'), value: 'summary' },
              { label: t('ops.mode.watch'), value: 'watch' },
            ]}
          />
          <Button
            size="small"
            icon={<ReloadOutlined />}
            loading={loading}
            onClick={() => void load(form.getFieldsValue(), view)}
          >
            {t('common.refresh')}
          </Button>
        </Space>
      }
    >
      <InlineFailures
        failures={[readFailure]}
        onRetry={() => void load(form.getFieldsValue(), view)}
      />
      <Form
        form={form}
        layout="inline"
        disabled={loading}
        style={{ marginBottom: 'var(--lp-space-4)', rowGap: 'var(--lp-space-2)' }}
        onFinish={(values: OpsFormValues) => void load(values, view)}
      >
        <Form.Item name="staleMinutes" label={t('ops.staleMinutes')} initialValue={15}>
          <InputNumber min={1} max={1440} step={5} style={{ width: 130 }} />
        </Form.Item>
        <Form.Item name="stalledMax" label={t('ops.stalledMax')}>
          <InputNumber min={0} max={10000} style={{ width: 120 }} />
        </Form.Item>
        <Form.Item name="cancelRequestedMax" label={t('ops.cancelRequestedMax')}>
          <InputNumber min={0} max={10000} style={{ width: 120 }} />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit">
            {t('ops.submit')}
          </Button>
        </Form.Item>
      </Form>

      {reading === null ? (
        loading ? (
          <Spin description={t('ops.loading')} />
        ) : (
          <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('ops.noReading')} />
        )
      ) : (
        <OpsReadingPanel reading={reading} />
      )}
    </Card>
  );
}
