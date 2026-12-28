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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * A line-delimited STDIO bridge to the HTTP MCP endpoint. It carries no tools of its own: each stdin line is one
 * JSON-RPC document, posted verbatim with the deployment's token, and the answer is written back as one line.
 *
 * <pre>
 * LIGHTNINGPOM_MCP_URL=http://127.0.0.1:8080/api/v1/mcp \
 * LIGHTNINGPOM_MCP_TOKEN=lpmcp... java -cp ... com.lightningpom.ai.controlplane.mcp.McpStdioBridge
 * </pre>
 */
public final class McpStdioBridge {

    private McpStdioBridge() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        String url = System.getenv().getOrDefault("LIGHTNINGPOM_MCP_URL", "http://127.0.0.1:8080/api/v1/mcp");
        String token = System.getenv("LIGHTNINGPOM_MCP_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("LIGHTNINGPOM_MCP_TOKEN is required");
            System.exit(2);
        }
        HttpRequest.Builder base = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        try (HttpClient client = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .build();
                BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                HttpRequest request = base.copy()
                        .POST(HttpRequest.BodyPublishers.ofString(line, StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> response =
                        client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                System.out.println(response.body());
                System.out.flush();
            }
        }
    }
}
