package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.docker.DockerRegistry;
import com.lightningpom.core.identity.UserDirectory;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.CreateDockerRegistryUseCase;
import com.lightningpom.core.usecase.DeleteDockerRegistryUseCase;
import com.lightningpom.core.usecase.ListDockerRegistriesUseCase;
import java.time.Clock;
import java.util.List;
import java.util.Map;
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

/**
 * The private registries a tenant may pull from.
 *
 * <p>Three routes, not four: a changed credential is a delete and a create, so there is no update that could
 * leave a row half-old. The create answer carries the row without its secret; the list carries no ciphertext
 * either, because a caller who may pull does not need to read the envelope.
 */
@RestController
@RequestMapping("/api/v1/docker-registries")
public class DockerRegistryController {

    private final CreateDockerRegistryUseCase create;
    private final ListDockerRegistriesUseCase list;
    private final DeleteDockerRegistryUseCase delete;
    private final Clock clock;
    private final UserDirectory users;

    public DockerRegistryController(
            CreateDockerRegistryUseCase create,
            ListDockerRegistriesUseCase list,
            DeleteDockerRegistryUseCase delete,
            Clock clock,
            UserDirectory users) {
        this.create = create;
        this.list = list;
        this.delete = delete;
        this.clock = clock;
        this.users = users;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RegistryView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateRegistry body) {
        DockerRegistry registry =
                create.create(caller, caller.tenant(), body.host(), body.username(), body.secret(), clock.instant());
        return view(registry, users.namesOf(List.of(registry.createdBy())));
    }

    @GetMapping
    public PageResult<RegistryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageResult<DockerRegistry> page = list.page(caller, caller.tenant(), PageRequest.of(current, size));
        Map<String, String> names = users.namesOf(page.records().stream()
                .<String>mapMulti((registry, target) -> target.accept(registry.createdBy()))
                .toList());
        return page.map(registry -> view(registry, names));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        delete.delete(caller, caller.tenant(), Uuids.registry(id), clock.instant());
    }

    private static RegistryView view(DockerRegistry registry, Map<String, String> names) {
        return new RegistryView(
                registry.id(),
                registry.host(),
                registry.username(),
                registry.createdBy(),
                names.get(registry.createdBy()),
                registry.createdAt().toEpochMilli());
    }

    public record CreateRegistry(String host, String username, String secret) {}

    /** The readable name rides beside the id; it is absent when no account answers, and the console keeps the id. */
    public record RegistryView(
            UUID id,
            String host,
            String username,
            String createdBy,
            String createdByName,
            long createdAtEpochMillis) {}
}
