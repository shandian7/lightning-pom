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
package com.lightningpom.core.build;

/**
 * The terminals of a rollback, as the console reads them.
 *
 * <p>A rollback is an operator's explicit undo, and its outcome is per target: one machine may take its
 * old content back while another refuses. The batch terminal says how many took it back and how many did
 * not, the same way a release's own terminal says how many landed.
 */
public enum BuildReleaseRollbackStatus {

    /** The rollback is still running. */
    RUNNING,

    /** Every target took its files back. */
    SUCCEEDED,

    /** Some targets took their files back and some did not. */
    PARTIAL,

    /** No target took its files back. */
    FAILED;

    public boolean isTerminal() {
        return this != RUNNING;
    }
}
