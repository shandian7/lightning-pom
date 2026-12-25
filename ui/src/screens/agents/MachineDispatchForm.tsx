// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { ThunderboltOutlined } from '@ant-design/icons';
import { Button, Card, Form, Input, InputNumber, Tag } from 'antd';
import type { CommandRun } from '../../api/api';
import { FileRootSelect } from '../../components/selectors/domainSelectors';
import { t } from '../../i18n/i18n';
import { Can } from '../../permissions/PermissionProvider';
import { ResultView } from './ResultView';
import type { DispatchValues } from './useMachineCommands';

export function MachineDispatchForm(props: {
  agentId: string;
  dispatching: boolean;
  result: CommandRun | null;
  onDispatch: (values: DispatchValues) => void | Promise<void>;
}) {
  return (
    <Card
      title={t('agents.dispatch.title')}
      extra={<Tag icon={<ThunderboltOutlined />}>{t('agents.dispatch.sync')}</Tag>}
    >
      <Form
        layout="vertical"
        onFinish={(values) => void props.onDispatch(values)}
        disabled={props.dispatching}
      >
        <Form.Item
          name="argv"
          label={t('agents.dispatch.argv')}
          extra={t('agents.dispatch.argvExtra')}
          rules={[{ required: true, message: t('agents.dispatch.needArgv') }]}
        >
          <Input.TextArea rows={3} placeholder={'sleep\n60'} />
        </Form.Item>
        <Form.Item
          name="rootId"
          label={t('agents.dispatch.rootId')}
          extra={t('agents.dispatch.rootIdExtra')}
        >
          <FileRootSelect
            agentId={props.agentId}
            ariaLabel={t('agents.dispatch.rootId')}
            placeholder={t('agents.dispatch.rootIdPlaceholder')}
            allowClear
          />
        </Form.Item>
        <Form.Item
          name="relativePath"
          label={t('agents.dispatch.relativePath')}
          extra={t('agents.dispatch.relativePathExtra')}
        >
          <Input placeholder={t('agents.dispatch.relativePathPlaceholder')} />
        </Form.Item>
        <Form.Item
          name="timeoutMillis"
          label={t('agents.dispatch.timeout')}
          initialValue={30000}
          rules={[{ required: true, message: t('agents.dispatch.needTimeout') }]}
        >
          <InputNumber min={1} max={600000} step={1000} style={{ width: 220 }} />
        </Form.Item>
        <Form.Item name="environment" label={t('agents.dispatch.environment')}>
          <Input.TextArea rows={2} placeholder={'LANG=zh_CN.UTF-8'} />
        </Form.Item>
        <Form.Item>
          <Can button="agents.dispatch">
            <Button type="primary" htmlType="submit" loading={props.dispatching}>
              {t('agents.dispatch.submit')}
            </Button>
          </Can>
        </Form.Item>
      </Form>
      {props.result !== null ? <ResultView result={props.result} /> : null}
    </Card>
  );
}
