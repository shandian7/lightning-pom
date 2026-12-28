// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button } from 'antd';
import { t } from '../i18n/i18n';

/**
 * A list the control plane cut at its cap is not a complete list (L3). The screens render this above the
 * table rather than letting a partial answer read as the whole tenant. When the screen offers to widen the
 * window, the notice carries the count and a load-more action; {@code total} names what even the widest
 * window still leaves out.
 */
export function TruncationNotice(props: {
  truncated: boolean;
  total?: number | undefined;
  shown?: number | undefined;
  onLoadMore?: (() => void) | undefined;
  /** The window ceiling: at it, the button cannot widen anything and is not shown (L3). */
  maxShown?: number | undefined;
  /**
   * Wording for a screen whose cap is not the control plane's own - the shared sentence says which cap
   * was hit, so a screen that was cut by a different limit has to say so itself.
   */
  message?: string;
}) {
  const { truncated, total, shown, onLoadMore, maxShown, message } = props;
  if (!truncated) {
    return null;
  }
  const count =
    total !== undefined && shown !== undefined
      ? t('common.truncatedCount', { shown, total })
      : undefined;
  const atCeiling = maxShown !== undefined && shown !== undefined && shown >= maxShown;
  return (
    <Alert
      type="warning"
      showIcon
      title={message ?? t('common.truncated')}
      description={count}
      action={
        onLoadMore === undefined || atCeiling ? undefined : (
          <Button size="small" onClick={onLoadMore}>
            {t('common.loadMore')}
          </Button>
        )
      }
      style={{ marginBottom: 'var(--lp-space-3)' }}
    />
  );
}
