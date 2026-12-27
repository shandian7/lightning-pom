// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Select, Spin, Typography } from 'antd';
import type { SelectProps } from 'antd';
import type { CSSProperties, ReactNode } from 'react';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { isFailure, type Failure, type Page } from '../../api/core';
import { resolve, t } from '../../i18n/i18n';

export interface EntityOption {
  /** The id the form submits. Never shown as the primary text. */
  value: string;
  /** The readable name: agent name, member display name, asset name, tenant display name. */
  label: string;
  /** Optional second line: login name, host, short id - readable context, not the primary handle. */
  secondary?: string | undefined;
  disabled?: boolean;
}

export type EntityFetcher = (
  query: string,
  current: number,
  size: number,
) => Promise<Page<EntityOption> | Failure>;

export interface EntitySelectProps {
  value?: string | string[] | undefined;
  onChange?: ((value: string | string[]) => void) | undefined;
  mode?: 'multiple' | undefined;
  fetch: EntityFetcher;
  placeholder: string;
  ariaLabel: string;
  allowClear?: boolean | undefined;
  disabled?: boolean | undefined;
  /**
   * The selected entity when it is not on the first page - the editing case. Without it antd falls back
   * to rendering the raw id, which is the exact anti-pattern this selector exists to remove.
   */
  initialOptions?: EntityOption[] | undefined;
  pageSize?: number | undefined;
  maxTagCount?: number | 'responsive' | undefined;
  style?: CSSProperties | undefined;
  className?: string | undefined;
}

function mergeOptions(
  base: readonly EntityOption[],
  extra: readonly EntityOption[],
): EntityOption[] {
  const seen = new Set<string>();
  const merged: EntityOption[] = [];
  for (const option of [...base, ...extra]) {
    if (seen.has(option.value)) {
      continue;
    }
    seen.add(option.value);
    merged.push(option);
  }
  return merged;
}

/**
 * A server-searched entity picker: it submits the id, shows the readable name and keeps the id in the
 * tooltip / copy path. The first page loads on mount; typing debounces into a `q` request; scrolling the
 * popup appends the next page. `initialOptions` is what makes an edit form show the current entity's
 * name before the user opens the dropdown.
 */
export function EntitySelect(props: EntitySelectProps): ReactNode {
  const size = props.pageSize ?? 20;
  const [fetched, setFetched] = useState<EntityOption[]>([]);
  const [loading, setLoading] = useState(false);
  const [failure, setFailure] = useState<Failure | null>(null);
  const [total, setTotal] = useState(0);
  const [query, setQuery] = useState('');
  const requestId = useRef(0);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const fetchRef = useRef(props.fetch);
  fetchRef.current = props.fetch;

  const load = useCallback(
    async (nextQuery: string, page: number, append: boolean) => {
      const id = requestId.current + 1;
      requestId.current = id;
      setLoading(true);
      setFailure(null);
      const answer = await fetchRef.current(nextQuery, page, size);
      if (id !== requestId.current) {
        return;
      }
      setLoading(false);
      if (isFailure(answer)) {
        setFailure(answer);
        return;
      }
      setTotal(answer.total);
      setFetched((current) => (append ? mergeOptions(current, answer.records) : answer.records));
    },
    [size],
  );

  useEffect(() => {
    void load('', 1, false);
  }, [load]);

  useEffect(
    () => () => {
      if (timer.current !== null) {
        clearTimeout(timer.current);
      }
    },
    [],
  );

  const allOptions = useMemo(
    () => mergeOptions(fetched, props.initialOptions ?? []),
    [fetched, props.initialOptions],
  );

  const handleSearch = (value: string) => {
    setQuery(value);
    if (timer.current !== null) {
      clearTimeout(timer.current);
    }
    timer.current = setTimeout(() => {
      void load(value, 1, false);
    }, 300);
  };

  const handlePopupScroll: SelectProps['onPopupScroll'] = (event) => {
    const target = event.currentTarget;
    if (loading || fetched.length >= total) {
      return;
    }
    if (target.scrollTop + target.offsetHeight < target.scrollHeight - 8) {
      return;
    }
    const next = Math.floor(fetched.length / size) + 1;
    void load(query, next, true);
  };

  return (
    <Select
      {...(props.mode === undefined ? {} : { mode: props.mode })}
      {...(props.value === undefined ? {} : { value: props.value })}
      onChange={(next) => props.onChange?.(next as string | string[])}
      options={allOptions}
      placeholder={props.placeholder}
      aria-label={props.ariaLabel}
      {...(props.allowClear === undefined ? {} : { allowClear: props.allowClear })}
      {...(props.disabled === undefined ? {} : { disabled: props.disabled })}
      showSearch
      filterOption={false}
      onSearch={handleSearch}
      onPopupScroll={handlePopupScroll}
      onOpenChange={(open) => {
        if (open && fetched.length === 0 && !loading) {
          void load(query, 1, false);
        }
      }}
      loading={loading}
      optionRender={(option) => {
        const entry = option.data as EntityOption;
        return (
          <div>
            <div>{entry.label}</div>
            {entry.secondary === undefined || entry.secondary === '' ? null : (
              <Typography.Text type="secondary" style={{ fontSize: 'var(--lp-font-xs)' }}>
                {entry.secondary}
              </Typography.Text>
            )}
          </div>
        );
      }}
      notFoundContent={
        loading ? (
          <Spin size="small" />
        ) : failure !== null ? (
          <Typography.Text type="danger">{resolve(failure.message)}</Typography.Text>
        ) : (
          t('common.empty')
        )
      }
      popupMatchSelectWidth={false}
      {...(props.mode === 'multiple' && props.maxTagCount !== undefined
        ? { maxTagCount: props.maxTagCount }
        : {})}
      style={{ minWidth: 240, ...props.style }}
      {...(props.className === undefined ? {} : { className: props.className })}
    />
  );
}
