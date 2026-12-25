// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Skeleton } from 'antd';
import { t } from '../i18n/i18n';

/**
 * The shared first paint of a list: six quiet lines that borrow the height of a real page, so the rows
 * that are on their way neither jump the screen nor leave a spinner floating over an empty table that
 * reads as "no data". Screens whose list has never answered render this instead of the table.
 *
 * The live region wraps the skeleton rather than living on it: antd's Skeleton drops unknown props
 * before the DOM, so an `aria-label` handed to it never reaches a screen reader. The status node
 * carries the announcement and the skeleton itself stays anonymous decoration inside it.
 */
export function ListSkeleton() {
  return (
    <div role="status" aria-live="polite" aria-label={t('common.loading')}>
      <Skeleton
        active
        title={false}
        paragraph={{ rows: 6, width: ['92%', '78%', '88%', '70%', '84%', '60%'] }}
        className="lp-list-skeleton"
      />
    </div>
  );
}
