// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { PlusOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { Button, Card, Flex, Input, Space, Tag, Typography } from 'antd';
import type { InputRef } from 'antd/es/input';
import type { RefObject } from 'react';
import type { AiProviderView } from '../../api/api';
import { t } from '../../i18n/i18n';

/** The provider list on the left of the AI models screen. */
export function AiProviderListCard(props: {
  providers: AiProviderView[];
  filteredProviders: AiProviderView[];
  selectedId: string | null;
  loading: boolean;
  platformAdmin: boolean;
  search: string;
  searchEditable: boolean;
  searchRef: RefObject<InputRef | null>;
  onRefresh: () => Promise<void>;
  onAddProvider: () => void;
  onSelect: (id: string) => void;
  onSearchChange: (value: string) => void;
  onSearchEditableChange: (editable: boolean) => void;
}) {
  const {
    providers,
    filteredProviders,
    selectedId,
    loading,
    platformAdmin,
    search,
    searchEditable,
    searchRef,
    onRefresh,
    onAddProvider,
    onSelect,
    onSearchChange,
    onSearchEditableChange,
  } = props;
  return (
    <Card
      className="lp-ai-providers"
      title={t('ai.models.providers')}
      extra={
        <Space>
          <Button
            type="text"
            size="small"
            icon={<ReloadOutlined />}
            aria-label={t('common.refresh')}
            loading={loading}
            onClick={() => void onRefresh()}
          />
          {platformAdmin && providers.length > 0 ? (
            <Button type="primary" size="small" icon={<PlusOutlined />} onClick={onAddProvider}>
              {t('ai.models.addProvider')}
            </Button>
          ) : null}
        </Space>
      }
    >
      {/* The API Key password box makes Blink treat this page as a login form and fill the
              nearest text input with the saved site credential. Search semantics plus a
              read-only-until-focus guard keep that out; see styles.css for the native clear cross. */}
      <Input
        ref={searchRef}
        allowClear
        prefix={<SearchOutlined />}
        type="search"
        name="ai-provider-search"
        autoComplete="off"
        role="searchbox"
        data-lpignore="true"
        data-1p-ignore="true"
        readOnly={!searchEditable}
        onFocus={() => onSearchEditableChange(true)}
        onBlur={() => onSearchEditableChange(false)}
        value={search}
        onChange={(event) => onSearchChange(event.target.value)}
        placeholder={t('ai.models.providerSearch')}
        aria-label={t('ai.models.providerSearch')}
      />
      <Flex vertical gap={4} className="lp-ai-provider-list">
        {filteredProviders.map((provider) => (
          <div
            key={provider.id}
            className={`lp-ai-provider-row ${provider.id === selectedId ? 'lp-ai-provider-row--selected' : ''}`}
          >
            <Button
              type={provider.id === selectedId ? 'primary' : 'text'}
              className="lp-ai-provider-select"
              onClick={() => onSelect(provider.id)}
            >
              <span className="lp-ai-provider-name">{provider.name}</span>
              <span className="lp-ai-provider-code">{provider.providerCode}</span>
            </Button>
            {!provider.enabled ? <Tag>{t('ai.models.disabled')}</Tag> : null}
          </div>
        ))}
        {filteredProviders.length === 0 ? (
          <Flex vertical gap={8} align="flex-start">
            <Typography.Text type="secondary">
              {providers.length === 0 ? t('ai.models.noProviders') : t('ai.models.noMatch')}
            </Typography.Text>
            {providers.length === 0 && platformAdmin ? (
              <Button size="small" type="primary" icon={<PlusOutlined />} onClick={onAddProvider}>
                {t('ai.models.addFirstProvider')}
              </Button>
            ) : null}
          </Flex>
        ) : null}
      </Flex>
    </Card>
  );
}
