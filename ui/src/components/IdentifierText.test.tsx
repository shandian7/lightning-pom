// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { IdentifierText, shortId } from './IdentifierText';

afterEach(cleanup);

describe('IdentifierText', () => {
  it('shows the readable label, never the full id, as the primary text', () => {
    render(<IdentifierText id="12345678-aaaa-bbbb-cccc-dddddddddddd" label="db-prod" />);
    expect(screen.getByText('db-prod')).toBeTruthy();
    expect(screen.queryByText('12345678-aaaa-bbbb-cccc-dddddddddddd')).toBeNull();
  });

  it('falls back to a short id when no label has arrived', () => {
    render(<IdentifierText id="12345678-aaaa-bbbb-cccc-dddddddddddd" />);
    expect(screen.getByText('12345678…')).toBeTruthy();
  });

  it('renders the empty marker rather than a blank cell', () => {
    render(<IdentifierText id={null} />);
    expect(screen.getByText('—')).toBeTruthy();
  });

  it('leaves short ids intact', () => {
    expect(shortId('asset-1')).toBe('asset-1');
  });
});
