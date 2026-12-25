/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lightningpom.platform.controlplane.error;

/**
 * The refusal as a caller sees it: prose for the person, and a stable {@code code} for the machine.
 *
 * <p>{@code code} is a decision of 2026-11-08, and it is deliberately not a translation hook. The prose
 * stays English because the contract says the sentence is for a human and the status code carries the
 * semantics, and 16 test assertions pin phrases inside it - a translated body would make those assertions
 * describe a language rather than a refusal. What a caller branches on is this field: it comes from the
 * same handler that decided the status, so it cannot disagree with the prose beside it, and an interface
 * can render its own sentence per code without parsing anything.
 *
 * <p>Two sites carry the protocol's own code ({@code CommandAbortRefusedException} and
 * {@code FileTransferRejectedException}) rather than inventing one, because the agent already named the
 * refusal and flattening it into a handler-local label would lose the distinction.
 *
 * <p>It is a top-level type rather than a record nested in the advice because the filter chain writes the
 * same document: the guards in {@code com.lightningpom.controlplane.security} answer a request before any
 * controller is reached, and importing the advice from there would make the layer that runs first depend
 * on the layer that runs last. One shape, one owner, reachable from both ends without that edge.
 */
public record ErrorView(String error, String code) {}
