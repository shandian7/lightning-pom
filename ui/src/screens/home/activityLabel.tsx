// Copyright 2026 LightningPom contributors
// SPDX-License-Identifier: Apache-2.0

/**
 * Home's activity column used to own these two helpers. They now live in the shared display layer so the
 * chain card, the own-trail list and this card cannot drift apart; the re-export keeps the existing
 * import path working while those call sites migrate.
 */
export { ActorName } from '../../components/ActorName';
export { actionLabel } from '../../components/auditLabels';
