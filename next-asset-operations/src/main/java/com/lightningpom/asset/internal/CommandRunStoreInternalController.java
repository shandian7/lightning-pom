package com.lightningpom.asset.internal;

import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.platform.controlplane.security.InternalCallers;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The command-run rows, as another service reads them.
 *
 * <p>A run belongs to the tenant that dispatched it, so the tenant travels with every read and a run of
 * another tenant is absent rather than answered. The answer is the digest summary: the row's own facts and
 * the byte counts, never the output text and never the argv.
 */
@RestController
@RequestMapping("/internal/command-run-store")
public class CommandRunStoreInternalController {

    private final CommandRunStore runs;

    public CommandRunStoreInternalController(CommandRunStore runs) {
        this.runs = runs;
    }

    /** One run of the caller's tenant, or a 404 when this tenant holds no such run. */
    @PostMapping("/find")
    public InternalApi.CommandRunSummary find(
            @RequestHeader HttpHeaders headers, @RequestBody InternalApi.FindCommandRunRequest request) {
        Principal caller = InternalCallers.principal(headers);
        TenantId tenant = TenantId.parse(request.tenantId());
        UUID id = InternalCallers.uuid(request.id(), "id");
        return InternalCallers.authorized(caller, () -> {
            RoleBasedAuthorizer.require(caller, Action.READ_COMMANDS, tenant);
            return runs.find(tenant, id)
                    .map(InternalApi.CommandRunSummary::of)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "no command run " + id + " in this tenant"));
        });
    }
}
