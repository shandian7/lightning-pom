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
package com.lightningpom.identity.client;

import java.util.UUID;

/**
 * The answer to closing one public door: which row, and whether this call was the one that closed it.
 *
 * <p>A revoked row stays as the evidence that the door existed; a late delivery that used it answers 401
 * rather than 404, so a closed door cannot be told apart from one that never existed.
 */
public record RevokedTrigger(UUID id, boolean revoked) {}
