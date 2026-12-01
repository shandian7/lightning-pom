import { Skeleton } from 'antd';
import { t } from '../i18n/i18n';

/**
 * The shared first paint of a list: six quiet lines that borrow the height of a real page, so the rows
 * that are on their way neither jump the screen nor leave a spinner floating over an empty table that
 * reads as "no data". Screens whose list has never answered render this instead of the table.
 */
export function ListSkeleton() {
  return (
    <Skeleton
      active
      title={false}
      paragraph={{ rows: 6, width: ['92%', '78%', '88%', '70%', '84%', '60%'] }}
      aria-label={t('common.loading')}
      className="lp-list-skeleton"
    />
  );
}
