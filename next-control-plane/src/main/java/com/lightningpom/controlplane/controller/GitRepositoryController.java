package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.CreateGitRepositoryUseCase;
import com.lightningpom.core.usecase.DeleteGitRepositoryUseCase;
import com.lightningpom.core.usecase.ListGitRepositoriesUseCase;
import java.time.Clock;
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
 * The git repositories a tenant may build from.
 *
 * <p>Three routes, not four: a changed credential is a delete and a create, so there is no update that could
 * leave a row half-old. The create answer carries the row without its secrets; the list carries no ciphertext
 * either, because a caller who may trigger a build does not need to read the envelope.
 */
@RestController
@RequestMapping("/api/v1/git-repositories")
public class GitRepositoryController {

    private final CreateGitRepositoryUseCase create;
    private final ListGitRepositoriesUseCase list;
    private final DeleteGitRepositoryUseCase delete;
    private final Clock clock;

    public GitRepositoryController(
            CreateGitRepositoryUseCase create,
            ListGitRepositoriesUseCase list,
            DeleteGitRepositoryUseCase delete,
            Clock clock) {
        this.create = create;
        this.list = list;
        this.delete = delete;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RepositoryView create(@AuthenticationPrincipal Principal caller, @RequestBody CreateRepository body) {
        return view(create.create(
                caller,
                caller.tenant(),
                body.kind(),
                body.url(),
                body.username(),
                body.password(),
                body.privateKey(),
                body.svnUrl(),
                body.svnUsername(),
                body.svnTrustAnchor(),
                body.svnDepth(),
                clock.instant()));
    }

    @GetMapping
    public PageResult<RepositoryView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return list.page(caller, caller.tenant(), PageRequest.of(current, size)).map(GitRepositoryController::view);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal Principal caller, @PathVariable String id) {
        delete.delete(caller, caller.tenant(), Uuids.repository(id), clock.instant());
    }

    private static RepositoryView view(GitRepository repository) {
        return new RepositoryView(
                repository.id(),
                repository.kind().name(),
                repository.url(),
                repository.svnUrl(),
                repository.username(),
                repository.svnUsername(),
                repository.svnTrustAnchor(),
                repository.svnDepth(),
                repository.createdBy(),
                repository.createdAt().toEpochMilli());
    }

    /**
     * The git fields and the svn fields are alternatives selected by {@code kind}; the secret is
     * {@code password} or {@code privateKey} for either protocol and is never read back. A body that names
     * one kind and fills the other kind's fields is refused by the use case rather than guessed at.
     */
    public record CreateRepository(
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth) {}

    public record RepositoryView(
            UUID id,
            String kind,
            String url,
            String svnUrl,
            String username,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            String createdBy,
            long createdAtEpochMillis) {}
}
