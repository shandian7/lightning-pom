package com.lightningpom.controlplane.controller;

import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.DeleteTenantVariableUseCase;
import com.lightningpom.core.usecase.ListTenantVariablesUseCase;
import com.lightningpom.core.usecase.SetTenantVariableUseCase;
import com.lightningpom.core.variable.TenantVariable;
import java.time.Clock;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant's environment variables (M15-5): names, never values.
 *
 * <p>The read returns the name, whether the value is sealed, and who touched it last - the same shape the asset
 * registry's list keeps, and for the same reason: a page that showed a plaintext value would make the console a
 * second copy of the configuration, and a page that showed a sealed one would have to decrypt it to be useful.
 *
 * <p>Writes are PUT under the name. A variable is a namespace entry rather than a resource with a life cycle:
 * re-declaring {@code DB_HOST} means the new value, and the answer says whether it replaced one so a console can
 * word the notice.
 */
@RestController
@RequestMapping("/api/v1/tenant-variables")
public class TenantVariableController {

    private final ListTenantVariablesUseCase list;
    private final SetTenantVariableUseCase set;
    private final DeleteTenantVariableUseCase delete;

    private final Clock clock;

    public TenantVariableController(
            ListTenantVariablesUseCase list,
            SetTenantVariableUseCase set,
            DeleteTenantVariableUseCase delete,
            Clock clock) {
        this.list = list;
        this.set = set;
        this.delete = delete;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<TenantVariableView> page(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, PageRequest.of(current, size)).map(TenantVariableView::of);
    }

    @PutMapping("/{key}")
    public TenantVariableView set(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String key,
            @RequestBody TenantVariableWrite body) {
        return TenantVariableView.of(
                set.set(caller, key, body.value(), Boolean.TRUE.equals(body.secret()), clock.instant()));
    }

    @DeleteMapping("/{key}")
    public TenantVariableDeleted delete(@AuthenticationPrincipal Principal caller, @PathVariable String key) {
        return new TenantVariableDeleted(key, delete.delete(caller, key, clock.instant()));
    }

    /** What the read面 may show: the name, whether it is sealed, and who touched it last. Never a value. */
    public record TenantVariableView(String key, boolean secret, long updatedAtEpochMillis, String updatedBy) {

        static TenantVariableView of(TenantVariable variable) {
            return new TenantVariableView(
                    variable.key(), variable.isSecret(), variable.updatedAt().toEpochMilli(), variable.updatedBy());
        }
    }

    /** {@code secret} defaults to false: a caller that does not say stores a plaintext value. */
    public record TenantVariableWrite(String value, Boolean secret) {}

    public record TenantVariableDeleted(String key, boolean removed) {}
}
