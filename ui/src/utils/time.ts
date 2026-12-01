import { localeTag } from '../i18n/i18n';

const FORMATTERS = new Map<string, Intl.DateTimeFormat>();

function formatter(locale: string, style: 'medium' | 'short' | 'date'): Intl.DateTimeFormat {
  const key = `${locale}|${style}`;
  let cached = FORMATTERS.get(key);
  if (cached === undefined) {
    cached =
      style === 'date'
        ? new Intl.DateTimeFormat(locale, { dateStyle: 'medium' })
        : new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: style });
    FORMATTERS.set(key, cached);
  }
  return cached;
}

function format(value: string | number | null, style: 'medium' | 'short' | 'date'): string {
  if (value === null) {
    return '—';
  }
  return formatter(localeTag(), style).format(new Date(value));
}

/** Server-generated instants (epoch millis), read in the browser's zone. Absolute, because a console is audited by time. */
export function when(value: string | number | null): string {
  return format(value, 'medium');
}

/** The same instant without the seconds field - the read stamps that ride along with card headers on narrow
 * screens, where the second hand is noise rather than signal and the shorter text keeps the header row whole.
 * A separate function, because table columns hand `when` straight to `render` and a second parameter there
 * would collide with the row argument.
 */
export function whenShort(value: string | number | null): string {
  return format(value, 'short');
}

/**
 * The day only: a list cell or a per-day bucket, where the clock time is noise. Shares the formatter cache
 * with `when`, so a table rendering one date per row does not construct an Intl instance per row.
 */
export function whenDate(value: string | number | null): string {
  return format(value, 'date');
}
