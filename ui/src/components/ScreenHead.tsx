// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { Typography } from 'antd';
import { t, type MessageKey } from '../i18n/i18n';

/**
 * The page head every screen carries: its catalogue code and its name. Screens that were built before
 * the convention (or grew detail/list branches) now render this once at the top of each branch, so an
 * operator always knows which screen they are on, whatever route landed them here.
 */
export function ScreenHead(props: { code: MessageKey; title: MessageKey }) {
  return (
    <div className="lp-page-head">
      <div>
        <span className="lp-page-code">{t(props.code)}</span>
        <Typography.Title level={2} className="lp-page-title">
          {t(props.title)}
        </Typography.Title>
      </div>
    </div>
  );
}
