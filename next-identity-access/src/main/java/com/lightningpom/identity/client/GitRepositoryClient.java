package com.lightningpom.identity.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.GitRepository;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.UUID;

/**
 * The build's git repositories, as the pipeline-build service owns them.
 *
 * <p>Every read and write crosses here: the rows and the credential envelope live in the owning service,
 * so the console's door in identity asks rather than reaching into the table.
 */
public interface GitRepositoryClient {

    /** One page of the tenant's repositories, without reading any credential back. */
    PageResult<GitRepository> pageGitRepositories(Principal caller, TenantId tenant, PageRequest request);

    /** Creates one repository and answers with the row the owning service stored. */
    GitRepository createGitRepository(
            Principal caller,
            TenantId tenant,
            String kind,
            String url,
            String username,
            String password,
            String privateKey,
            String svnUrl,
            String svnUsername,
            String svnTrustAnchor,
            String svnDepth,
            Instant now);

    /** Removes one repository; the answer says whether there was one to remove. */
    void deleteGitRepository(Principal caller, TenantId tenant, UUID repositoryId, Instant now);
}
