// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { InboxOutlined, QuestionCircleOutlined } from '@ant-design/icons';
import { Button, Drawer, Form, Input, Select, Space, Tag, Tooltip, Typography } from 'antd';
import type { DragEvent, RefObject } from 'react';
import type { KbDatasetView } from '../../../api/api';
import { t } from '../../../i18n/i18n';
import type { ImportValues } from './model';

export function ImportDrawer(props: {
  open: boolean;
  onClose: () => void;
  form: ReturnType<typeof Form.useForm<ImportValues>>[0];
  datasets: KbDatasetView[];
  selectedDataset: KbDatasetView | null;
  dragActive: boolean;
  onDragActiveChange: (active: boolean) => void;
  file: { name: string; size: number; text: string } | null;
  fileError: string | null;
  reading: boolean;
  fileInputRef: RefObject<HTMLInputElement | null>;
  onReadFile: (file: File) => void;
  onDrop: (event: DragEvent<HTMLButtonElement>) => void;
  onClearFile: () => void;
  onRemoveFile: () => void;
  text: string;
  estimatedChunks: number;
  busy: boolean;
  onSubmit: (values: ImportValues) => void;
}) {
  return (
    <Drawer
      open={props.open}
      title={t('kb.import.title')}
      size={560}
      onClose={props.onClose}
      destroyOnHidden
    >
      <Form form={props.form} layout="vertical" onFinish={props.onSubmit}>
        <Form.Item name="datasetId" label={t('kb.import.dataset')} rules={[{ required: true }]}>
          <Select
            options={props.datasets.map((dataset) => ({
              value: dataset.id,
              label: dataset.name,
            }))}
          />
        </Form.Item>
        <Form.Item label={t('kb.import.selected')}>
          <button
            type="button"
            className={`lp-kb-dropzone${props.dragActive ? ' lp-kb-dropzone--active' : ''}`}
            onClick={() => props.fileInputRef.current?.click()}
            onKeyDown={(event) => {
              if (event.key === 'Enter' || event.key === ' ') {
                event.preventDefault();
                props.fileInputRef.current?.click();
              }
            }}
            onDragOver={(event) => {
              event.preventDefault();
              props.onDragActiveChange(true);
            }}
            onDragLeave={() => props.onDragActiveChange(false)}
            onDrop={props.onDrop}
          >
            <InboxOutlined className="lp-kb-dropzone-icon" />
            <div>{t('kb.import.dropzone')}</div>
            <Typography.Text type="secondary">{t('kb.import.support')}</Typography.Text>
          </button>
          <input
            ref={props.fileInputRef}
            type="file"
            accept=".txt,.md,text/plain,text/markdown"
            hidden
            onChange={(event) => {
              const picked = event.target.files?.[0];
              if (picked) {
                props.onReadFile(picked);
              }
              event.target.value = '';
            }}
          />
          {props.reading ? (
            <Typography.Text type="secondary">{t('kb.import.reading')}</Typography.Text>
          ) : null}
          {props.file ? (
            <Space className="lp-kb-file-row">
              <Tag>{`${props.file.name} · ${(props.file.size / 1024).toFixed(1)} KiB`}</Tag>
              <Button size="small" onClick={props.onRemoveFile}>
                {t('kb.import.remove')}
              </Button>
            </Space>
          ) : null}
          {props.fileError ? (
            <Typography.Text type="danger">
              {props.fileError}{' '}
              <Button size="small" type="link" onClick={() => props.fileInputRef.current?.click()}>
                {t('failure.retry')}
              </Button>
            </Typography.Text>
          ) : null}
        </Form.Item>
        <Form.Item name="title" label={t('kb.column.title')} rules={[{ required: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item
          name="sourceType"
          label={
            <Space size={4}>
              {t('kb.column.source')}
              <Tooltip title={t('kb.field.sourceHint')}>
                <QuestionCircleOutlined />
              </Tooltip>
            </Space>
          }
        >
          <Select options={['SOP', 'MANUAL', 'TICKET'].map((value) => ({ value, label: value }))} />
        </Form.Item>
        <Form.Item
          name="sourceRef"
          label={
            <Space size={4}>
              {t('kb.column.sourceRef')}
              <Tooltip title={t('kb.field.sourceRefHint')}>
                <QuestionCircleOutlined />
              </Tooltip>
            </Space>
          }
        >
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="content" label={t('kb.column.content')}>
          <Input.TextArea
            rows={8}
            placeholder={t('kb.ingest.placeholder')}
            onChange={props.onClearFile}
            disabled={props.file !== null}
          />
        </Form.Item>
        <Space>
          <Typography.Text type="secondary">
            {t('kb.import.charCount', { count: props.text.length })}
          </Typography.Text>
          <Typography.Text type="secondary">
            {t('kb.import.chunkEstimate', { count: props.estimatedChunks })}
          </Typography.Text>
        </Space>
        <div className="lp-kb-submit">
          <Button
            type="primary"
            htmlType="submit"
            loading={props.busy}
            disabled={!props.selectedDataset}
          >
            {t('kb.action.ingest')}
          </Button>
        </div>
      </Form>
    </Drawer>
  );
}
