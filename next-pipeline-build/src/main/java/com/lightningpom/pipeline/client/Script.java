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
package com.lightningpom.pipeline.client;

import com.lightningpom.core.script.ScriptKind;
import java.util.UUID;

/**
 * The script facts the pipeline service reads about a stored script.
 *
 * <p>The script library belongs to the asset-operations service. This is the shape of it that crosses the
 * boundary: the identity of the script and the kind that says how its body is read. Nothing else about the
 * row - the body, the default arguments, the owner - is the pipeline service's business.
 */
public record Script(UUID id, ScriptKind kind) {}
