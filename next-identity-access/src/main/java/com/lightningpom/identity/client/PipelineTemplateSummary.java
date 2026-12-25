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
 * One pipeline template, as the pipeline-build service reports it.
 *
 * <p>Like the definition, only the identity service's own three questions are answered here: the id, the
 * name, and whether the template may cross a tenant boundary at all. That last answer is the service's to
 * give - it owns the stage shapes - so the port asks rather than re-derives.
 */
public record PipelineTemplateSummary(UUID id, String name) {}
