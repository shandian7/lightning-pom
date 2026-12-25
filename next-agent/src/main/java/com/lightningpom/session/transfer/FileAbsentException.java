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
package com.lightningpom.session.transfer;

/**
 * The file a peer named is not there.
 *
 * <p>A distinct type rather than a reason sentence on {@link FileRejectedException}, because the answer
 * the agent sends back is a code and the caller branches on it: "there was nothing to read" and "the path
 * is not one this agent will read" are different answers, and a release's rollback capture has to tell
 * them apart without parsing text. The message still carries the rule, for the operator reading a log.
 */
public final class FileAbsentException extends FileRejectedException {

    public FileAbsentException(String reason) {
        super(reason);
    }
}
