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
package com.lightningpom.agent.file;

import com.lightningpom.protocol.MsgType;

/**
 * Where a file frame goes once the protocol says it must be sent.
 *
 * <p>Both directions answer with frames, and what a reply <em>is</em> belongs to the protocol while how it
 * is <em>sent</em> belongs to the session. Handing the file code this instead of a session object is what
 * lets the state machines be tested without a network, and it keeps the pull server from depending on a
 * push receiver just to get a word for "write this out".
 */
@FunctionalInterface
public interface TransferSink {

    void send(MsgType type, Object body);
}
