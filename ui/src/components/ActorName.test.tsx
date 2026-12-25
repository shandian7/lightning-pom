// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { ActorName } from './ActorName';

afterEach(cleanup);

describe('ActorName', () => {
  it('prefers the readable display name and keeps the id out of the text', () => {
    render(<ActorName actor="12345678-aaaa-bbbb-cccc-dddddddddddd" displayName="Alice" />);
    expect(screen.getByText('Alice')).toBeTruthy();
    expect(screen.queryByText('12345678-aaaa-bbbb-cccc-dddddddddddd')).toBeNull();
  });

  it('collapses a long opaque id to the operator prefix', () => {
    render(<ActorName actor="12345678-aaaa-bbbb-cccc-dddddddddddd" />);
    expect(screen.getByText(/· 12345678…/)).toBeTruthy();
  });

  it('leaves a short id readable as-is', () => {
    render(<ActorName actor="mcp:alice" />);
    expect(screen.getByText('mcp:alice')).toBeTruthy();
  });
});
