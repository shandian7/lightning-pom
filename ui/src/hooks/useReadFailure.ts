// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { useState } from 'react';
import type { Failure } from '../api/core';

/**
 * The failure slot of one read: a card or drawer fetches on its own, shows the answer through
 * `InlineFailures`, and clears it by setting null when the operator retries.
 *
 * <p>Extracted because thirty-odd screens declared the same pair and reset it by hand; the tuple shape
 * keeps every call site a drop-in replacement for the `useState` line it replaces.
 */
export function useReadFailure() {
  return useState<Failure | null>(null);
}
