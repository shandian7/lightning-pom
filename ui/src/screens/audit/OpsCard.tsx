import { ReloadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Divider,
  Empty,
  Form,
  InputNumber,
  Segmented,
  Space,
  Spin,
  Tag,
  Typography,
} from 'antd';
import { useCallback, useEffect, useState } from 'react';
import {
  isFailure,
  readOpsSummary,
  readOpsWatch,
  type OpsSummary,
  type OpsWatch,
} from '../../api/api';
import { InlineFailures } from '../../components/InlineFailures';
import { escalatedFailure } from '../../components/failurePolicy';
import type { Reporter } from '../../components/FailureAlert';
import { t } from '../../i18n/i18n';
import { useReadFailure } from '../../hooks/useReadFailure';

type OpsView = 'summary' | 'watch';

type OpsFormValues = {
  staleMinutes?: number;
  stalledMax?: number;
  cancelRequestedMax?: number;
};

type OpsReading = { view: 'summary'; data: OpsSummary } | { view: 'watch'; data: OpsWatch };

export function OpsCard(props: { report: Reporter }) {
  const onFailure = props.report('ops');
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
        <>
          {reading.view === 'watch' ? (
            <Typography.Paragraph type="secondary" style={{ marginTop: 'var(--lp-space-0)' }}>
              {t('ops.watchExplainer')}
            </Typography.Paragraph>
          ) : null}
          {!reading.data.complete ? (
            <Alert
              type="info"
              showIcon
              title={t('ops.floorNotice')}
              style={{ marginBottom: 'var(--lp-space-3)' }}
            />
          ) : null}
          {reading.view === 'summary' ? (
            <>
              <Descriptions size="small" column={2} title={t('ops.accounts')}>
                <Descriptions.Item label={t('ops.members')}>
                  {reading.data.members}
                </Descriptions.Item>
                <Descriptions.Item label={t('ops.activeOwners')}>
                  {reading.data.activeOwners}
                </Descriptions.Item>
                <Descriptions.Item label={t('ops.cannotSignIn')}>
                  {reading.data.cannotSignIn}
                </Descriptions.Item>
                <Descriptions.Item label={t('account.owingPasswordChange')}>
                  {reading.data.owingPasswordChange}
                </Descriptions.Item>
              </Descriptions>
              <Typography.Paragraph type="secondary" style={{ margin: 'var(--lp-space-1) 0 0' }}>
                {t('ops.ownerExplainer', { agents: reading.data.agents })}
              </Typography.Paragraph>
              <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
            </>
          ) : null}
          <Descriptions
            size="small"
            column={3}
            title={t('ops.machinesTitle', { minutes: reading.data.staleMinutes })}
          >
            <Descriptions.Item label={t('common.active')}>{reading.data.agents}</Descriptions.Item>
            <Descriptions.Item label={t('common.revoked')}>
              {reading.data.revokedAgents}
            </Descriptions.Item>
            <Descriptions.Item label={t('ops.stale')}>{reading.data.staleAgents}</Descriptions.Item>
          </Descriptions>
          <Divider style={{ margin: 'var(--lp-space-3) 0' }} />
          <Descriptions size="small" column={3} title={t('ops.transfers')}>
            <Descriptions.Item label={t('ops.inFlight')}>
              {floor(reading.data.complete, reading.data.inFlightTransfers)}
            </Descriptions.Item>
            <Descriptions.Item label={t('ops.cancelRequested')}>
              {floor(reading.data.complete, reading.data.cancelRequestedTransfers)}
            </Descriptions.Item>
            <Descriptions.Item label={t('ops.stalledInFlight')}>
              {floor(reading.data.complete, reading.data.stalledInFlightTransfers)}
            </Descriptions.Item>
          </Descriptions>
          <Typography.Text
            type="secondary"
            style={{
              fontSize: 'var(--lp-font-xs)',
              display: 'block',
              marginTop: 'var(--lp-space-2)',
            }}
          >
            {t('ops.expiredInstructions', {
              count: reading.data.expiredAbortInstructions,
            })}
          </Typography.Text>
          <Typography.Text
            type={reading.data.auditGaps > 0 ? 'danger' : 'secondary'}
            style={{
              fontSize: 'var(--lp-font-xs)',
              display: 'block',
              marginTop: 'var(--lp-space-1)',
            }}
          >
            {t('ops.auditGaps', { count: reading.data.auditGaps })}
          </Typography.Text>
          <div style={{ marginTop: 'var(--lp-space-3)' }}>
            {reading.data.judged ? (
              reading.data.flags.length === 0 ? (
                <Tag color="green">{t('ops.judgedClean')}</Tag>
              ) : (
                reading.data.flags.map((flag) => (
                  <Alert
                    key={flag}
                    type="warning"
                    showIcon
                    title={t('ops.flag')}
                    description={<Typography.Text code>{flag}</Typography.Text>}
                    style={{ marginBottom: 'var(--lp-space-2)' }}
                  />
                ))
              )
            ) : (
              <Typography.Text type="secondary">{t('ops.unjudged')}</Typography.Text>
            )}
          </div>
        </>
      )}
    </Card>
  );
}

function floor(complete: boolean, value: number): string {
  return complete ? String(value) : `≥ ${value}`;
}
