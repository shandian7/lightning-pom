import { localeTag } from '../i18n/i18n';

const FORMATTERS = new Map<string, Intl.DateTimeFormat>();

function formatter(locale: string, timeStyle: 'medium' | 'short'): Intl.DateTimeFormat {
  const key = `${locale}|${timeStyle}`;
  let cached = FORMATTERS.get(key);
  if (cached === undefined) {
    cached = new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle });
    FORMATTERS.set(key, cached);
  }
  return cached;
}

function format(value: string | number | null, timeStyle: 'medium' | 'short'): string {
  if (value === null) {
    return '—';
  }
  return formatter(localeTag(), timeStyle).format(new Date(value));
}

/** Server-generated instants (epoch millis), read in the browser's zone. Absolute, because a console is audited by time. */
export function when(value: string | number | null): string {
  return format(value, 'medium');
}

/**
 * The same instant without the seconds field - the read stamps that ride along with card headers on narrow
 * screens, where the second hand is noise rather than signal and the shorter text keeps the header row whole.
 * A separate function, because table columns hand `when` straight to `render` and a second parameter there
 * would collide with the row argument.
 */
export function whenShort(value: string | number | null): string {
  return format(value, 'short');
}
