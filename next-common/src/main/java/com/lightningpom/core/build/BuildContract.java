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
 * The validation constants the build contract records and the build domain share.
 *
 * <p>{@code BuildJob}, {@code BuildOutcome} and the SVN jobs live in the shared kernel because the runner
 * and the agent speak them across a process boundary, while {@code BuildRun} and {@code BuildConfig} stay
 * with the build service that owns those rows. A constant both sides read therefore needs one home: it
 * lives here, and the domain classes point at it instead of repeating the literal.
 */
public final class BuildContract {

    /** The shape of a commit object name: a lower-case SHA-1 or SHA-256. */
    public static final String COMMIT_SHAPE = "[0-9a-f]{40}|[0-9a-f]{64}";

    /** How many artifact paths one build may collect. */
    public static final int MAX_ARTIFACT_PATHS = 8;

    /** How long one artifact path may be. */
    public static final int MAX_ARTIFACT_PATH_CHARS = 256;

    /** How long a build keeps its workspaces and artifacts, in days. */
    public static final int MAX_RETENTION_DAYS = 365;

    private BuildContract() {}
}
