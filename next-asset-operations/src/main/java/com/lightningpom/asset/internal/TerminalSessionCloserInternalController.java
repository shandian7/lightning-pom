package com.lightningpom.asset.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.terminal.TerminalSessionCloser;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Closes live terminal sockets held by this service when identity suspends a tenant or an asset goes away.
 */
@RestController
@RequestMapping("/internal/terminal-session-closer")
public class TerminalSessionCloserInternalController {

    private final TerminalSessionCloser terminals;

    public TerminalSessionCloserInternalController(TerminalSessionCloser terminals) {
        this.terminals = terminals;
    }

    @PostMapping("/close-tenant")
    public void closeTenant(@RequestBody CloseTenantRequest request) {
        terminals.closeTenant(TenantId.parse(request.tenantId()), request.reason() == null ? "" : request.reason());
    }

    @PostMapping("/close-asset")
    public void closeAsset(@RequestBody CloseAssetRequest request) {
        terminals.closeAll(
                TenantId.parse(request.tenantId()),
                UUID.fromString(request.assetId()),
                request.reason() == null ? "" : request.reason());
    }

    public record CloseTenantRequest(String tenantId, String reason) {}

    public record CloseAssetRequest(String tenantId, String assetId, String reason) {}
}
