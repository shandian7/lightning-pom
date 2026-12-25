// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Type-level consumption of the generated contract.
 *
 * <p>The generator in `UiContractFreshnessTest` writes five truths about the control plane; until now the
 * console only read the answer codes and the record shapes. Routes, protocol codes and request-body fields
 * were restated by hand, so a renamed controller path or a misspelled JSON key compiled clean and failed at
 * runtime - as a 404 or as a body the server silently ignored. This module turns the other three truths
 * into types the request wrappers and call sites have to satisfy.
 */

import type { API_ERROR_CODES, API_REQUEST_FIELDS, API_ROUTES } from './api-contract.generated';

/** One generated entry, e.g. `GET /api/v1/agents/{agentId}/commands`. */
export type ApiRoute = (typeof API_ROUTES)[number];

/** The path half of a route, with the controller's `{placeholder}` spelling. */
export type ApiPath = ApiRoute extends `${string} ${infer Path}` ? Path : never;

/** The verb half, kept for the wrappers' own documentation and future method checks. */
export type ApiMethod = ApiRoute extends `${infer Method} ${string}` ? Method : never;

/**
 * Replaces every `{placeholder}` with the `${string}` TypeScript infers for an interpolated id. A path
 * like `/api/v1/assets/{id}/files` therefore accepts `/api/v1/assets/${assetId}/files` but rejects a
 * path whose fixed segments do not exist on any controller.
 */
type Filled<Path extends string> = Path extends `${infer Before}{${string}}${infer After}`
  ? `${Before}${string}${Filled<After>}`
  : Path;

export type ConcretePath = Filled<ApiPath>;

/**
 * Paths no controller declares, so the generator cannot see them: Spring Security's logout filter owns
 * `/api/v1/logout` (`SecurityConfiguration.logoutUrl`). Named rather than smuggled into `ApiCallPath` as
 * an untyped string - the reverse witness in `api.ts` fails if one of them ever becomes a generated
 * route and the exemption turns into a duplicate.
 */
export type FilterHandledPath = '/api/v1/logout';

/** Query strings are appended after the route, not part of the generated literal. */
export type KnownPath = ConcretePath | FilterHandledPath;
export type ApiCallPath = KnownPath | `${KnownPath}?${string}`;

/** The protocol's own refusal codes, reused verbatim by the advice for the machine's refusals. */
export type ApiErrorCode = (typeof API_ERROR_CODES)[number];

/** The request records the generator saw, and the fields each one accepts. */
export type ApiRequestRecord = keyof typeof API_REQUEST_FIELDS;
export type ApiRequestField<Record_ extends ApiRequestRecord> =
  (typeof API_REQUEST_FIELDS)[Record_][number];
