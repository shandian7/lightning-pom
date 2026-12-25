// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useEffect } from 'react';
import type { Page, PipelineDefinitionSummaryView } from '../../api/api';
import { clearReturnContext, readReturnContext } from './navigation';

/**
 * Opening a row unmounts this list; the fragment keeps page/filter, and this bookmark restores the scroll
 * position and puts focus back on the same row's Detail control. Consume it only once the row exists: the
 * first paint can still be a skeleton or a previous page while the answer is in flight.
 */
export function usePipelineListReturnFocus(
  page: Page<PipelineDefinitionSummaryView> | null,
  listPrefix: string,
  listContext: string,
) {
  // Opening a row unmounts this list; the fragment keeps page/filter, and this bookmark restores the
  // scroll position and puts focus back on the same row's Detail control. Consume it only once the row
  // exists: the first paint can still be a skeleton or a previous page while the answer is in flight.
  useEffect(() => {
    if (page === null) return;
    const target = readReturnContext();
    const prefix = listPrefix || listContext;
    // Browser Back/Forward restores focus itself. A forward navigation has usually already restored the
    // button and consumed the bookmark; do not steal focus again from the history-restored element.
    if (target === null || target.prefix !== prefix) return;
    let frame = 0;
    let cancelled = false;
    const restore = () => {
      if (cancelled) return;
      const button = document.querySelector<HTMLElement>(`[data-pipeline-return="${target.id}"]`);
      if (button) {
        const scroller =
          document.querySelector<HTMLElement>('.lp-page') ??
          document.querySelector<HTMLElement>('.lp-content');
        if (scroller) scroller.scrollTop = target.scrollTop;
        if (!button.matches(':focus')) button.focus({ preventScroll: true });
        clearReturnContext();
        return;
      }
      frame = requestAnimationFrame(restore);
    };
    frame = requestAnimationFrame(restore);
    return () => {
      cancelled = true;
      cancelAnimationFrame(frame);
    };
  }, [page, listPrefix, listContext]);
}
