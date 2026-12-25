// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

import { describe, expect, it } from 'vitest';
import { guidanceFor } from './failureGuidance';

describe('the failure guidance registry', () => {
  it('turns a known code into a label and a next step', () => {
    expect(guidanceFor('SYSTEM_CERTIFICATE_UNAVAILABLE')).toMatchObject({
      tag: { key: 'failure.tag.config' },
      hint: { key: 'failure.hint.systemCertificateUnavailable' },
      scope: { key: 'failure.scope.systemCertificateUnavailable' },
    });
    expect(guidanceFor('AGENT_UNREACHABLE')).toMatchObject({
      tag: { key: 'failure.tag.connection' },
      hint: { key: 'failure.hint.agentOffline' },
    });
    expect(guidanceFor('PIPELINE_GRAPH_INVALID')).toMatchObject({
      tag: { key: 'failure.tag.pipeline' },
      hint: { key: 'failure.hint.pipelineDefinition' },
    });
  });

  it('does not invent guidance for a code it has never seen', () => {
    expect(guidanceFor('FUTURE_CODE')).toBeUndefined();
    expect(guidanceFor(null)).toBeUndefined();
  });
});
