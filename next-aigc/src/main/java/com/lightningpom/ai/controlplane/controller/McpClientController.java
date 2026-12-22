package com.lightningpom.ai.controlplane.controller;

import com.lightningpom.controlplane.mcp.McpClientService;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The OWNER-only management surface for MCP clients. The token is returned once by register and never again. */
@RestController
@RequestMapping("/api/v1/mcp-clients")
public class McpClientController {

    private final McpClientService clients;

    public McpClientController(McpClientService clients) {
        this.clients = clients;
    }

    @GetMapping
    public PageResult<McpClientService.View> page(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(required = false) Integer current,
            @RequestParam(required = false) Integer size) {
        return clients.page(caller, PageRequest.of(current, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public McpClientService.Registration register(
            @AuthenticationPrincipal Principal caller, @RequestBody Register request) {
        return clients.register(caller, request.name(), request.clientId(), Role.valueOf(request.role()));
    }

    @DeleteMapping("/{id}")
    public McpClientService.View revoke(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return clients.revoke(caller, id);
    }

    @PostMapping("/{id}/test")
    public McpClientService.TestResult test(@AuthenticationPrincipal Principal caller, @PathVariable UUID id) {
        return clients.test(caller, id);
    }

    public record Register(String name, String clientId, String role) {}
}
