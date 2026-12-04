import { useEffect } from 'react';

/**
 * A horizontally scrolling antd table body is a keyboard region: without a tab stop, an operator who does
 * not use a pointer cannot reach columns past the right edge. antd does not put `tabIndex` on that inner
 * `.ant-table-content` div, so the console makes it focusable once per mutation. The rule is deliberately
 * limited to that class; ordinary page overflow already has the shell's own scroll containers.
 */
export function useFocusableTableScroll(): void {
  useEffect(() => {
    const update = () => {
      for (const region of document.querySelectorAll<HTMLElement>('.ant-table-content')) {
        if (region.tabIndex < 0) {
          region.tabIndex = 0;
        }
      }
    };
    update();
    const observer = new MutationObserver(update);
    observer.observe(document.body, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ['style', 'class'],
    });
    window.addEventListener('resize', update);
    return () => {
      observer.disconnect();
      window.removeEventListener('resize', update);
    };
  }, []);
}
