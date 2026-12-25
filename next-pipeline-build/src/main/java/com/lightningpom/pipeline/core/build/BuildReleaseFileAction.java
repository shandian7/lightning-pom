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
package com.lightningpom.pipeline.core.build;

/**
 * What a release did to one file on one machine, and therefore what a rollback has to undo.
 *
 * <p>The two states are the whole model of a file-level rollback, and they are decided by whether the file
 * was there before the release:
 *
 * <ul>
 *   <li>{@link #CREATED} - the release brought the file into existence. Undoing it means removing the
 *       file, and there was no old content to keep.
 *   <li>{@link #REPLACED} - the file was there and the release overwrote it. Undoing it means putting the
 *       old content back.
 * </ul>
 *
 * <p>Nothing else is a state. A directory is not a state (a release never snapshots a tree), and a file the
 * release did not touch is not a state (there is nothing to undo).
 */
public enum BuildReleaseFileAction {

    /** The release created the file; a rollback deletes it. */
    CREATED,

    /** The release replaced an existing file; a rollback puts the old content back. */
    REPLACED
}
