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
 * Where one captured file stands in the rollback that may undo it.
 *
 * <p>The captured row starts {@link #PENDING}, because the release changed the file and nobody has undone
 * that yet. A rollback moves it to {@link #ROLLED_BACK} when the old content is back (or the new file is
 * gone), and to {@link #ROLLBACK_FAILED} when it could not be.
 */
public enum BuildReleaseFileRollbackState {

    /** The release changed this file and nobody has undone it yet. */
    PENDING,

    /** The file is back the way it was before the release. */
    ROLLED_BACK,

    /** The rollback could not put this file back. */
    ROLLBACK_FAILED
}
