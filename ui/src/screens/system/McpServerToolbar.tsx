// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { Button, Input, Select } from 'antd';
import { t } from '../../i18n/i18n';

export function McpServerToolbar(props: {
  searchInput: string;
  onSearchInput: (value: string) => void;
  onSearch: (value: string) => void;
  enabledFilter: boolean | null;
  onEnabledFilter: (value: boolean | null) => void;
  onRefresh: () => void;
  onCreate: () => void;
}) {
  return (
    <div className="lp-mcp-toolbar">
      <Button type="primary" icon={<PlusOutlined />} onClick={props.onCreate}>
        {t('mcp.servers.create')}
      </Button>
      <Input.Search
        className="lp-mcp-search"
        allowClear
        value={props.searchInput}
        onChange={(event) => props.onSearchInput(event.target.value)}
        onSearch={props.onSearch}
        placeholder={t('mcp.servers.search')}
        aria-label={t('mcp.servers.search')}
        // The compact search button is icon-only; the visually hidden label gives screen readers the
        // same name the input already carries.
        enterButton={
          <>
            <span className="lp-visually-hidden">{t('mcp.servers.search')}</span>
            <SearchOutlined aria-hidden="true" />
          </>
        }
      />
      <Select<string>
        allowClear
        aria-label={t('mcp.servers.filterEnabled')}
        placeholder={t('mcp.servers.filterEnabled')}
        {...(props.enabledFilter === null ? {} : { value: String(props.enabledFilter) })}
        style={{ minWidth: 150 }}
        onChange={(value) => props.onEnabledFilter(value === undefined ? null : value === 'true')}
        options={[
          { value: 'true', label: t('mcp.servers.enabled') },
          { value: 'false', label: t('mcp.servers.disabled') },
        ]}
      />
      <Button icon={<ReloadOutlined aria-hidden="true" />} onClick={props.onRefresh}>
        {t('common.refresh')}
      </Button>
    </div>
  );
}
