// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { CloudDownloadOutlined, CloudUploadOutlined } from '@ant-design/icons';
import {
  Alert,
  Button,
  Card,
  Checkbox,
  Descriptions,
  Form,
  Input,
  Tag,
  Typography,
  Upload,
} from 'antd';
import type { UploadFile } from 'antd';
import type { PushAnswer } from '../../api/api';
import { IdentifierText } from '../../components/IdentifierText';
import { FileRootSelect } from '../../components/selectors/domainSelectors';
import { t } from '../../i18n/i18n';

/**
 * The push and pull forms, one card each. They hold no state of their own: the file picker's list and
 * the busy/answer flags stay with the screen, which owns the transfer reads the two forms refresh.
 */
export function PushCard(props: {
  agentId: string;
  fileList: UploadFile[];
  onFileListChange: (files: UploadFile[]) => void;
  pushed: PushAnswer | null;
  pushing: boolean;
  onPush: (values: { rootId: string; path: string; replace?: boolean }) => void;
}) {
  return (
    <Card
      title={t('push.title')}
      extra={<Tag icon={<CloudUploadOutlined />}>{t('push.transferKind')}</Tag>}
    >
      <Form layout="vertical" onFinish={props.onPush} disabled={props.pushing}>
        <Form.Item label={t('push.file')} required>
          <Upload
            maxCount={1}
            fileList={props.fileList}
            beforeUpload={() => false}
            onChange={({ fileList: next }) => props.onFileListChange(next)}
          >
            <Button icon={<CloudUploadOutlined />}>{t('push.choose')}</Button>
          </Upload>
        </Form.Item>
        <Form.Item
          name="rootId"
          label={t('push.rootId')}
          rules={[{ required: true, message: t('push.needRootId') }]}
        >
          <FileRootSelect
            agentId={props.agentId}
            ariaLabel={t('push.rootId')}
            placeholder={t('push.rootExample')}
            style={{ width: 240 }}
          />
        </Form.Item>
        <Form.Item
          name="path"
          label={t('push.path')}
          rules={[{ required: true, message: t('push.needPath') }]}
        >
          <Input placeholder={t('push.pathExample')} />
        </Form.Item>
        <Form.Item name="replace" valuePropName="checked">
          <Checkbox>{t('push.replace')}</Checkbox>
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={props.pushing}>
            {t('push.submit')}
          </Button>
        </Form.Item>
      </Form>
      {props.pushed !== null ? (
        <Descriptions
          column={1}
          size="small"
          items={[
            {
              label: t('ledger.transferId'),
              children: <IdentifierText id={props.pushed.transferId} copyable />,
            },
            { label: t('common.bytes'), children: props.pushed.sizeBytes },
            {
              label: t('common.digest'),
              children: (
                <Typography.Text code copyable>
                  {props.pushed.sha256}
                </Typography.Text>
              ),
            },
          ]}
        />
      ) : null}
    </Card>
  );
}

export function PullCard(props: {
  agentId: string;
  pulled: { filename: string; bytes: number; sha256: string } | null;
  pulling: boolean;
  onPull: (values: { rootId: string; path: string }) => void;
}) {
  return (
    <Card
      title={t('pull.title')}
      extra={<Tag icon={<CloudDownloadOutlined />}>{t('pull.stream')}</Tag>}
    >
      <Form layout="vertical" onFinish={props.onPull} disabled={props.pulling}>
        <Form.Item
          name="rootId"
          label={t('push.rootId')}
          rules={[{ required: true, message: t('pull.needRootId') }]}
        >
          <FileRootSelect
            agentId={props.agentId}
            ariaLabel={t('push.rootId')}
            placeholder={t('push.rootExample')}
            style={{ width: 240 }}
          />
        </Form.Item>
        <Form.Item
          name="path"
          label={t('pull.path')}
          rules={[{ required: true, message: t('push.needPath') }]}
        >
          <Input placeholder={t('push.pathExample')} />
        </Form.Item>
        <Form.Item>
          <Button type="primary" htmlType="submit" loading={props.pulling}>
            {t('pull.submit')}
          </Button>
        </Form.Item>
      </Form>
      {props.pulled !== null ? (
        <>
          <Alert
            type="success"
            showIcon
            title={t('pull.done', { filename: props.pulled.filename, bytes: props.pulled.bytes })}
            description={t('pull.doneBody')}
            style={{ marginBottom: 'var(--lp-space-3)' }}
          />
          <Typography.Paragraph
            copyable={{ text: props.pulled.sha256 }}
            style={{ marginBottom: 'var(--lp-space-0)' }}
          >
            <Typography.Text code>{props.pulled.sha256}</Typography.Text>
          </Typography.Paragraph>
        </>
      ) : null}
    </Card>
  );
}
