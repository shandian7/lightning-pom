// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Alert, Button, Space } from 'antd';
import { Component, type ErrorInfo, type ReactNode } from 'react';
import { t } from '../i18n/i18n';

/**
 * L10 (2026-11-12): a render error used to unmount the whole console, leaving a blank page with a stack in
 * the browser console. This boundary keeps the shell and tells the operator what happened. It is placed
 * per screen (keyed by tab in App), so one screen failing does not take the others down and switching tabs
 * remounts it clean; two actions are always safe - retry this screen, or reload the whole page.
 */
export class ErrorBoundary extends Component<{ children: ReactNode }, { failed: boolean }> {
  state = { failed: false };

  static getDerivedStateFromError(): { failed: boolean } {
    return { failed: true };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    // The console is the only place a frontend error can go today; a monitoring hook can replace this line.
    console.error('[lightningpom] a screen failed to render', error, info.componentStack);
  }

  render(): ReactNode {
    if (!this.state.failed) {
      return this.props.children;
    }
    return (
      <Alert
        type="error"
        showIcon
        title={t('failure.boundary.title')}
        description={t('failure.boundary.body')}
        action={
          <Space size={8}>
            <Button size="small" type="primary" onClick={() => this.setState({ failed: false })}>
              {t('failure.boundary.retry')}
            </Button>
            <Button size="small" onClick={() => window.location.reload()}>
              {t('failure.boundary.reload')}
            </Button>
          </Space>
        }
        style={{ margin: 'var(--lp-space-6)' }}
      />
    );
  }
}
