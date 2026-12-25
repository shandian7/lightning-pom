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
 * A file request that will not be served, with the rule that says why.
 *
 * <p>A distinct type rather than {@code IllegalArgumentException} or {@code IOException} because every
 * caller here is answering a peer over the wire: the rejection is an expected outcome that has to travel
 * back as a named reason, not a stack trace, and it must not be confused with the disk actually failing.
 */
public class FileRejectedException extends RuntimeException {

    public FileRejectedException(String reason) {
        super(reason);
    }
}
