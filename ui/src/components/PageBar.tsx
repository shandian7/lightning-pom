// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Pagination } from 'antd';
import type { Page } from '../api/api';

/**
 * The page control every paged list shares. It renders nothing for an empty list - "0 rows" needs no
 * pager and an empty control reads as a broken one - and it keeps the size changer, because a roster of
 * five audit-heavy screens is not read at one page length.
 *
 * <p>The page is one-based and comes from the server's own answer, so deleting a row does not silently
 * move the reader to a different page: the next request asks for the page they were on.
 */
export function PageBar<T>(props: {
  page: Page<T> | null;
  onChange: (current: number, size: number) => void;
  /**
   * The gap above the pager. The default keeps the pager off a table it follows; a caller that already
   * stacks its children in a `Flex gap` passes 0, or the gap and this margin add into a double step.
   */
  marginTop?: number;
}) {
  const { page, onChange } = props;
  if (page === null || page.total === 0) {
    return null;
  }
  return (
    <Pagination
      style={{ marginTop: props.marginTop ?? 12, textAlign: 'right' }}
      size="small"
      current={page.current}
      pageSize={page.size}
      total={page.total}
      showSizeChanger
      pageSizeOptions={[10, 20, 50, 100]}
      onChange={onChange}
    />
  );
}
