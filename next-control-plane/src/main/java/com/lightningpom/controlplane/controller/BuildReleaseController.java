package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ListBuildReleasesUseCase;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * One configuration's releases across its runs.
 *
 * <p>This is the console's rollback picker: the previous successful batch may belong to a run that has
 * already left the recent-runs window, so a history assembled from the run list alone would silently lose
 * exactly the row the operator needs. The read is the build domain's, and its shape is the same
 * {@link BuildRunController.ReleaseView} the per-run history answers, so the console has one type.
 */
@RestController
@RequestMapping("/api/v1/build-configs/{configId}/releases")
public class BuildReleaseController {

    private final ListBuildReleasesUseCase listReleases;

    public BuildReleaseController(ListBuildReleasesUseCase listReleases) {
        this.listReleases = listReleases;
    }

    @GetMapping
    public PageResult<BuildRunController.ReleaseView> releases(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String configId,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return listReleases
                .pageForConfig(caller, caller.tenant(), Uuids.repository(configId), PageRequest.of(current, size))
                .map(BuildRunController.ReleaseView::of);
    }
}
