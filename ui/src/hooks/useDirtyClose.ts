import { Modal } from 'antd';
import { useCallback, useEffect } from 'react';
import { t } from '../i18n/i18n';

/**
 * The shared "unsaved draft" exit. A complex editor can have several doors - the X, the mask, Esc, a
 * Cancel button, a menu click or browser Back - and each one must ask the same question in the same
 * words, or an operator quickly learns which exits are safe to use and which are not.
 *
 * <p>The route guard is deliberately narrow: it only watches `hashchange`, because this console owns
 * its navigation through the fragment. When a dirty editor's hash moves, the old URL is restored before
 * the confirmation opens, so choosing "keep editing" leaves the operator on the same address they were
 * on, rather than on whatever page the click was trying to reach. Full-page unload still gets the
 * browser's own beforeunload prompt.
 */
export function confirmDiscard(onConfirm: () => void): void {
  Modal.confirm({
    title: t('common.discardTitle'),
    content: t('common.discardBody'),
    okText: t('common.discardOk'),
    cancelText: t('common.rethink'),
    okButtonProps: { danger: true },
    onOk: onConfirm,
  });
}

export function useDirtyClose(dirty: boolean, onClose: () => void) {
  const requestClose = useCallback(() => {
    if (!dirty) {
      onClose();
      return;
    }
    confirmDiscard(onClose);
  }, [dirty, onClose]);

  useEffect(() => {
    if (!dirty) {
      return;
    }
    const restoreRoute = (event: HashChangeEvent) => {
      // preventDefault is called for intent and clarity; a hash write has already happened by the time
      // hashchange fires, so the real repair is putting the previous URL back before asking.
      event.preventDefault();
      window.history.replaceState(null, '', event.oldURL);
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
    };
  }, [dirty, requestClose]);

  return requestClose;
}
