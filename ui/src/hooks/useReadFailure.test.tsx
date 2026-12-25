// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { act, cleanup, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import type { Failure } from '../api/core';
import { useReadFailure } from './useReadFailure';

afterEach(cleanup);

describe("a read's failure slot", () => {
  it('starts clear, holds the failure it is given, and clears on retry', () => {
    const { result } = renderHook(() => useReadFailure());
    expect(result.current[0]).toBeNull();

    const failure: Failure = {
      kind: 'unreachable',
      code: null,
      message: { key: 'failure.unreachable' },
      detail: { key: 'failure.unreachable' },
    };
    act(() => result.current[1](failure));
    expect(result.current[0]).toBe(failure);

    act(() => result.current[1](null));
    expect(result.current[0]).toBeNull();
  });
});
