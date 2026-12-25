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
package com.lightningpom.asset.core.transfer;

import java.time.Instant;
import java.util.function.Predicate;

/**
 * The spool's answer to "what is on your disk that nobody is driving".
 *
 * <p>Implemented by the control plane's spool and asked once per pull entry, because this project does not
 * add a timer. The predicate is the ledger's half of the question: a leftover whose row has already ended is
 * not an orphan, and asking before the expensive digest is what keeps a published file from being re-read on
 * every pull until the age sweep takes it.
 */
public interface SpoolLeftoverSource {

    SpoolLeftovers leftovers(Instant now, Predicate<String> stillInFlight);
}
