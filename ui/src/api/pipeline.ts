// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * The pipeline API, split by sub-domain behind one barrel so screens keep importing it through `./api`.
 *
 * <p>The endpoints, their request/response types and the path helpers used to live in one 1,600-line module.
 * Each sub-domain module now owns its slice; this file only re-exports them, preserving the public surface
 * the facade (`api.ts`) and the barrel test expect.
 */
export * from './pipeline/artifacts';
export * from './pipeline/chains';
export * from './pipeline/definitions';
export * from './pipeline/grants';
export * from './pipeline/queue';
export * from './pipeline/runs';
export * from './pipeline/stages';
export * from './pipeline/templates';
export * from './pipeline/triggers';
export * from './pipeline/types';
