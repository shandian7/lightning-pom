// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { EnumTag, enumLabel } from './EnumTag';

afterEach(cleanup);

describe('EnumTag', () => {
  it('falls back to the raw value while a domain has no catalog entry', () => {
    expect(enumLabel('not-a-domain', 'RUNNING')).toBe('RUNNING');
    render(<EnumTag domain="not-a-domain" value="RUNNING" />);
    expect(screen.getByText('RUNNING')).toBeTruthy();
  });
});
