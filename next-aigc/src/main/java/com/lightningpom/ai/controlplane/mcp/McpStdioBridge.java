package com.lightningpom.ai.controlplane.mcp;

import java.io.BufferedReader;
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

    public static void main(String[] args) throws Exception {
        String url = System.getenv().getOrDefault("LIGHTNINGPOM_MCP_URL", "http://127.0.0.1:8080/api/v1/mcp");
        String token = System.getenv("LIGHTNINGPOM_MCP_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("LIGHTNINGPOM_MCP_TOKEN is required");
            System.exit(2);
        }
        HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        HttpRequest.Builder base = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        try (BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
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
