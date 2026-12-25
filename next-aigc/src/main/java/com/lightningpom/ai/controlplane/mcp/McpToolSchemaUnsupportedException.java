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
package com.lightningpom.ai.controlplane.mcp;

/**
 * A tool was submitted for approval although its input schema uses constructs the model projection does not
 * support. The answer carries the stable TOOL_SCHEMA_UNSUPPORTED code; the policy's raw findings stay in the
 * server log so no remote-controlled text reaches the console.
 */
public final class McpToolSchemaUnsupportedException extends RuntimeException {

    public McpToolSchemaUnsupportedException() {
        super("the tool input schema uses unsupported constructs");
    }
}
