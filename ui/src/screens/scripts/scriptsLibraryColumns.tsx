// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Button } from 'antd';
import type { TableProps } from 'antd';
import type { ScriptView } from '../../api/api';
import { EnumTag } from '../../components/EnumTag';
import { IdentifierText } from '../../components/IdentifierText';
import { t } from '../../i18n/i18n';
import { when } from '../../utils/time';
import { scrollToTop } from '../../utils/scroll';

/** Library table columns: name, kind, description, updated stamp, actor and the open door. */
export function scriptsLibraryColumns(input: {
  locale: string;
  navigate: (next: string, replace?: boolean) => void;
}): TableProps<ScriptView>['columns'] {
  const { navigate } = input;
  return [
    { title: t('common.name'), dataIndex: 'name', key: 'name', width: 200 },
    {
      title: t('scripts.kind'),
      dataIndex: 'kind',
      key: 'kind',
      width: 110,
      render: (value: ScriptView['kind']) => <EnumTag domain="scriptKind" value={value} />,
    },
    {
      title: t('scripts.description'),
      dataIndex: 'description',
      key: 'description',
      render: (value: string) => (value.length > 0 ? value : '—'),
    },
    {
      title: t('scripts.updatedAt'),
      dataIndex: 'updatedAtEpochMillis',
      key: 'updatedAt',
      width: 180,
      render: when,
    },
    {
      title: t('scripts.updatedBy'),
      dataIndex: 'updatedBy',
      key: 'updatedBy',
      width: 160,
      render: (value: string, row: ScriptView) => (
        <IdentifierText id={value} label={row.updatedByName} />
      ),
    },
    {
      title: t('common.actions'),
      key: 'open',
      width: 110,
      render: (_: unknown, script: ScriptView) => (
        <Button
          size="small"
          onClick={() => {
            navigate(`${script.id}/content`);
            scrollToTop();
          }}
        >
          {t('scripts.open')}
        </Button>
      ),
    },
  ];
}
