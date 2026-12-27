// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button, Drawer, Form, Input, Radio, Select, Space } from 'antd';
import { useEffect, useState } from 'react';
import type { BuildRepositoryWrite, RepositoryKind, SvnDepth } from '../../api/api';
import { useDirtyClose } from '../../hooks/useDirtyClose';
import { t } from '../../i18n/i18n';

/** The repository form's values: the credential secret rides separately from the URL fields. */
export type RepositoryForm = {
  kind: RepositoryKind;
  url?: string;
  username?: string;
  svnUrl?: string;
  svnUsername?: string;
  svnTrustAnchor?: string;
  svnDepth?: SvnDepth;
  password?: string;
  privateKey?: string;
};

/**
 * The "create repository" drawer. The form instance lives here: opening resets the fields to the Git
 * defaults, and the SVN/Git shapes swap on the kind radio. The credential never comes back after a save -
 * a rotation is a delete plus a create, which is why this drawer only ever creates.
 */
const INITIAL_VALUES: RepositoryForm = { kind: 'GIT', svnDepth: 'infinity' };

/** Fixed key order keeps the snapshot independent of antd's field registration order. */
function snapshot(values: Partial<RepositoryForm> | undefined): string {
  return JSON.stringify({
    kind: values?.kind ?? 'GIT',
    url: values?.url ?? '',
    username: values?.username ?? '',
    svnUrl: values?.svnUrl ?? '',
    svnUsername: values?.svnUsername ?? '',
    svnTrustAnchor: values?.svnTrustAnchor ?? '',
    svnDepth: values?.svnDepth ?? 'infinity',
    password: values?.password ?? '',
    privateKey: values?.privateKey ?? '',
  });
}

export function RepositoryDrawer(props: {
  open: boolean;
  busy: string | null;
  onClose: () => void;
  onCreate: (values: RepositoryForm) => void;
}) {
  const [form] = Form.useForm<RepositoryForm>();
  // Reset is an explicit backfill, not a dirty change. The normalized snapshot also recognizes a change
  // back to the defaults instead of leaving the form "dirty" merely because a field was touched.
  const [draft, setDraft] = useState<Partial<RepositoryForm> | null>(null);
  const repositoryKind = draft?.kind ?? 'GIT';
  const dirty = props.open && draft !== null && snapshot(draft) !== snapshot(INITIAL_VALUES);
  const requestClose = useDirtyClose(dirty, props.onClose);
  useEffect(() => {
    if (props.open) {
      form.resetFields();
      setDraft(form.getFieldsValue(true));
    } else {
      setDraft(null);
    }
  }, [props.open, form]);
  return (
    <Drawer
      title={t('builds.repositories.create')}
      open={props.open}
      size={520}
      onClose={requestClose}
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={{ kind: 'GIT', svnDepth: 'infinity' }}
        onFinish={props.onCreate}
        onValuesChange={(_, values) => setDraft(values)}
        disabled={props.busy === 'repository'}
      >
        <Form.Item name="kind" label={t('builds.repositories.kind')}>
          <Radio.Group
            options={[
              { label: 'Git', value: 'GIT' },
              { label: 'SVN', value: 'SVN' },
            ]}
          />
        </Form.Item>
        {repositoryKind === 'SVN' ? (
          <>
            <Form.Item
              name="svnUrl"
              label={t('builds.repositories.svnUrl')}
              rules={[{ required: true, message: t('builds.repositories.needSvnUrl') }]}
              extra={t('builds.repositories.svnUrlHint')}
            >
              <Input placeholder="https://svn.example.com/acme/trunk" />
            </Form.Item>
            <Form.Item
              name="svnUsername"
              label={t('builds.repositories.svnUsername')}
              rules={[{ required: true, message: t('builds.repositories.needSvnUsername') }]}
            >
              <Input />
            </Form.Item>
            <Form.Item
              name="svnTrustAnchor"
              label={t('builds.repositories.svnTrustAnchor')}
              extra={t('builds.repositories.svnTrustAnchorHint')}
            >
              <Input.TextArea rows={4} spellCheck={false} />
            </Form.Item>
            <Form.Item name="svnDepth" label={t('builds.repositories.svnDepth')}>
              <Select
                options={[
                  { value: 'infinity', label: t('builds.repositories.svnDepth.infinity') },
                  { value: 'files', label: t('builds.repositories.svnDepth.files') },
                  { value: 'immediates', label: t('builds.repositories.svnDepth.immediates') },
                  { value: 'empty', label: t('builds.repositories.svnDepth.empty') },
                ]}
              />
            </Form.Item>
          </>
        ) : (
          <>
            <Form.Item
              name="url"
              label={t('builds.repositories.url')}
              rules={[{ required: true, message: t('builds.repositories.needUrl') }]}
            >
              <Input placeholder="https://git.example.com/acme/widget.git" />
            </Form.Item>
            <Form.Item
              name="username"
              label={t('builds.repositories.username')}
              rules={[{ required: true, message: t('builds.repositories.needUsername') }]}
            >
              <Input />
            </Form.Item>
          </>
        )}
        <Form.Item name="password" label={t('builds.repositories.password')}>
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          name="privateKey"
          label={t('builds.repositories.privateKey')}
          extra={t('builds.repositories.secretHint')}
        >
          <Input.TextArea rows={4} spellCheck={false} />
        </Form.Item>
        <Space>
          <Button type="primary" htmlType="submit" loading={props.busy === 'repository'}>
            {t('common.save')}
          </Button>
          <Button onClick={requestClose}>{t('common.cancel')}</Button>
        </Space>
      </Form>
    </Drawer>
  );
}

/** The form's values as the write the API takes; an empty secret stays undefined so the old one survives. */
export function repositoryWriteRequest(values: RepositoryForm): BuildRepositoryWrite {
  const kind = values.kind ?? 'GIT';
  return {
    kind,
    ...(values.password?.length ? { password: values.password } : {}),
    ...(values.privateKey?.length ? { privateKey: values.privateKey } : {}),
    ...(kind === 'SVN'
      ? {
          ...(values.svnUrl === undefined ? {} : { svnUrl: values.svnUrl }),
          ...(values.svnUsername === undefined ? {} : { svnUsername: values.svnUsername }),
          ...(values.svnTrustAnchor?.trim()
            ? { svnTrustAnchor: values.svnTrustAnchor.trim() }
            : {}),
          svnDepth: values.svnDepth ?? 'infinity',
        }
      : {
          ...(values.url === undefined ? {} : { url: values.url }),
          ...(values.username === undefined ? {} : { username: values.username }),
        }),
  };
}
