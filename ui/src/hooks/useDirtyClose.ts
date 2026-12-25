// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { App as AntApp } from 'antd';
import { useCallback, useEffect, useRef } from 'react';
import { t } from '../i18n/i18n';

/**
 * The shared "unsaved draft" exit. A complex editor can have several doors - the X, the mask, Esc, a
 * Cancel button, a menu click or browser Back - and each one must ask the same question in the same
 * words, or an operator quickly learns which exits are safe to use and which are not.
 *
 * <p>The route guard is deliberately narrow: it only watches `hashchange`, because this console owns
 * its navigation through the fragment. When a dirty editor's hash moves, the old URL is restored before
 * the confirmation opens. Discarding replays the attempted destination after `onClose`; choosing to
 * keep editing clears it and leaves the operator on the restored URL. Full-page unload still gets the
 * browser's own beforeunload prompt.
 */
type AntdModal = ReturnType<typeof AntApp.useApp>['modal'];

function confirmDiscard(modal: AntdModal, onConfirm: () => void, onCancel?: () => void): void {
  modal.confirm({
    title: t('common.discardTitle'),
    content: t('common.discardBody'),
    okText: t('common.discardOk'),
    cancelText: t('common.rethink'),
    okButtonProps: { danger: true },
    /*
     * antd's ActionButton closes the instance modal only when the action returns a promise (or takes the
     * close function as its argument); a bare synchronous callback is treated as "the caller owns closing",
     * which under jsdom leaves the dialog up and stacks the next confirmation on top of it.
     */
    onOk: async () => onConfirm(),
    onCancel: async () => onCancel?.(),
  });
}

export function useDirtyClose(dirty: boolean, onClose: () => void) {
  const { modal } = AntApp.useApp();
  const pendingHash = useRef<string | null>(null);
  const routePromptOpen = useRef(false);
  const replayingRoute = useRef(false);
  const requestClose = useCallback(() => {
    if (!dirty) {
      onClose();
      return;
    }
    confirmDiscard(
      modal,
      () => {
        const destination = pendingHash.current;
        pendingHash.current = null;
        routePromptOpen.current = false;
        if (destination !== null && window.location.hash !== destination) {
          // Replay before unmounting: the cleanup clears the pending bookmark, and onClose may be a
          // no-op in a hook-only caller. Mark the programmatic replay so this still-mounted guard does
          // not mistake it for a second user navigation and restore the old URL again.
          replayingRoute.current = true;
          window.location.hash = destination;
          window.setTimeout(() => {
            replayingRoute.current = false;
          }, 0);
        }
        onClose();
      },
      () => {
        pendingHash.current = null;
        routePromptOpen.current = false;
      },
    );
  }, [dirty, modal, onClose]);

  useEffect(() => {
    if (!dirty) {
      return;
    }
    const restoreRoute = (event: HashChangeEvent) => {
      if (routePromptOpen.current || replayingRoute.current) return;
      // preventDefault is called for intent and clarity; a hash write has already happened by the time
      // hashchange fires, so the real repair is putting the previous URL back before asking.
      event.preventDefault();
      const oldUrl = new URL(event.oldURL);
      const attemptedHash = new URL(event.newURL).hash;
      pendingHash.current = attemptedHash;
      routePromptOpen.current = true;
      window.history.replaceState(null, '', `${oldUrl.pathname}${oldUrl.search}${oldUrl.hash}`);
      requestClose();
    };
    const blockUnload = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    window.addEventListener('hashchange', restoreRoute);
    window.addEventListener('beforeunload', blockUnload);
    return () => {
      window.removeEventListener('hashchange', restoreRoute);
      window.removeEventListener('beforeunload', blockUnload);
      pendingHash.current = null;
      routePromptOpen.current = false;
    };
  }, [dirty, requestClose]);

  return requestClose;
}
