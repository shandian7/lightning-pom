// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
import { clearChunkRecovery, installChunkRecovery } from './bootstrap/chunkRecovery';
import { ErrorBoundary } from './components/ErrorBoundary';
import { preloadInitialLocale, t } from './i18n/i18n';
import './styles.css';
import { applyInitialContrast, applyTextScale, initialThemeMode } from './theme';

const shell = document.getElementById('lightningpom-shell');
if (shell === null) {
  // The delivery assertion in next-archtests looks for this id inside the packaged jar, so a page without it
  // means the build did not land where the backend expects it - worth failing loudly at load time.
  throw new Error(t('shell.mountMissing'));
}

// Set before the first render: the stylesheet keys its painted surfaces on this attribute, and an operator
// whose machine is dark should not get one light frame while React resolves the same preference.
document.documentElement.dataset.theme = initialThemeMode();
// The two other system/remembered preferences are applied here too: an operator who needs larger text or
// higher contrast must not get a default-sized, low-contrast first frame before React resolves the store.
applyInitialContrast();
applyTextScale();

// Installed before the first render so a modulepreload failure during the initial load is caught too. A clean
// mount clears the retry mark, giving the next deploy a fresh single retry.
installChunkRecovery();

async function bootstrap(mount: HTMLElement): Promise<void> {
  // English is a separate lazily fetched chunk; a saved English preference loads it before the first render so
  // the operator never sees a Chinese frame. Default Chinese needs nothing extra.
  await preloadInitialLocale();
  renderConsole(mount);
  // React 19 dropped render's completion callback; a microtask after the synchronous commit clears the retry
  // mark once the app is up, giving the next deploy a fresh single retry.
  queueMicrotask(clearChunkRecovery);
}

void bootstrap(shell).catch((failure: unknown) => {
  console.error('console bootstrap failed', failure);
});

function renderConsole(mount: HTMLElement): void {
  createRoot(mount).render(
    <StrictMode>
      <ErrorBoundary>
        <App />
      </ErrorBoundary>
    </StrictMode>,
  );
}
